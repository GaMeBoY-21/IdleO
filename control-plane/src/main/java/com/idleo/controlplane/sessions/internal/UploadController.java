package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdempotentRequests;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.identity.OpenToHeldAccounts;
import com.idleo.controlplane.identity.RequiresAcceptedTerms;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A renter's uploads, My files (ADR 0019, ADR 0022): a folder of files or one file, each file PUT by the client
 * straight to storage through pre-signed links asked for as it goes: in parts, then completed; or, when the caller opens
 * the upload that way, in pieces (ADR 0104), each recorded as it lands. A ready upload is a session's input by its id, as
 * often as the renter likes; one in pieces can be while it's still arriving.
 */
@RestController
@RequestMapping("/v1/uploads")
class UploadController {

    static final int DEFAULT_PAGE = 20;
    static final int MAX_PAGE = 100;
    /** Storage's limit on parts in one multipart upload. */
    static final int MAX_PARTS = 10_000;
    /** The most files one complete call takes; a folder of more completes over several calls. */
    static final int MAX_COMPLETE = 100;

    private final UploadService uploads;
    private final UploadParts parts;
    private final UploadPieces pieces;
    private final UploadPieceStore pieceStore;
    private final UploadStore store;
    private final UploadFileStore files;

    private final AppealUploads appeals;
    private final SupportUploads support;

    UploadController(
            UploadService uploads,
            UploadParts parts,
            UploadPieces pieces,
            UploadPieceStore pieceStore,
            UploadStore store,
            UploadFileStore files,
            AppealUploads appeals,
            SupportUploads support) {
        this.support = support;
        this.pieces = pieces;
        this.pieceStore = pieceStore;
        this.appeals = appeals;
        this.uploads = uploads;
        this.parts = parts;
        this.store = store;
        this.files = files;
    }

    /** A file to upload: its path relative to the upload (a folder's {@code config.json}), and its size. */
    record UploadFileRequest(
            @NotBlank String path, @NotNull @Min(0) Long sizeBytes) {}

    /**
     * @param name what My files calls it: the folder's name, or the file's
     * @param files at most 1,000, the upload at most 40 GiB together
     * @param layout {@code pieces} to send each file in pieces (ADR 0104), which the upload's pieceSizeBytes then says;
     *     left out, or for an appeal's file, each is sent whole in parts
     */
    record CreateUploadRequest(
            @NotBlank String name,
            @NotEmpty @Size(max = MAX_PARTS) List<@Valid @NotNull UploadFileRequest> files,

            @Schema(allowableValues = {"files", "appeal", "support"}) @Nullable
            String purpose,

            @Schema(allowableValues = {"parts", "pieces"}) @Nullable
            String layout) {}

    /** A piece about to be sent: of which file, its number from 1, and how long its object will be. */
    record PieceLinkRequest(
            @NotBlank String path,
            @NotNull @Min(1) Integer number,
            @NotNull @Min(1) Long storedBytes) {}

    record PieceLinksRequest(
            @NotEmpty @Size(max = UploadPieces.MAX_PIECES) List<@Valid @NotNull PieceLinkRequest> pieces) {}

    /** Where to PUT one piece. */
    record UploadPieceLink(String path, int number, String url) {}

    record UploadPieceLinks(List<UploadPieceLink> pieces, Instant urlsExpireAt) {}

    /**
     * A piece that has been sent.
     *
     * @param originalBytes how many of the file's bytes it holds, from (number - 1) pieces in
     * @param storedBytes how long its object is
     * @param sha256 of those bytes of the file, in hex; the laptop checks it before the job reads them
     * @param encoding how the object holds them
     */
    record SentPiece(
            @NotBlank String path,
            @NotNull @Min(1) Integer number,
            @NotNull @Min(1) Long originalBytes,
            @NotNull @Min(1) Long storedBytes,
            @NotBlank @Size(max = 64) String sha256,

            @NotNull @Schema(allowableValues = {"plain"}) String encoding) {}

    record RecordPiecesRequest(
            @NotEmpty @Size(max = UploadPieces.MAX_PIECES) List<@Valid @NotNull SentPiece> pieces) {}

    /**
     * Where the upload stands after some pieces were recorded.
     *
     * @param arrivedBytes how much of it storage has
     */
    record RecordedPieces(
            @Schema(allowableValues = {"pending", "ready", "failed", "expired", "deleted"})
            String status,

            long sizeBytes,
            long arrivedBytes) {}

    /** Part links for one file: its path as created, and up to 100 part numbers. */
    record PartLinksRequest(
            @NotBlank String path,

            @NotEmpty @Size(max = UploadParts.MAX_LINKS) List<@NotNull @Min(1) @Max(MAX_PARTS) Integer> partNumbers) {}

    /** A part as uploaded: its number and the ETag storage returned for its PUT. */
    record UploadedPart(
            @NotNull @Min(1) @Max(MAX_PARTS) Integer number,
            @NotBlank String etag) {}

    /** One file's parts, every one of them; none for an empty file. */
    record CompletedFile(
            @NotBlank String path,
            @NotNull @Size(max = MAX_PARTS) List<@Valid @NotNull UploadedPart> parts) {}

    record CompleteUploadRequest(
            @NotEmpty @Size(max = MAX_COMPLETE) List<@Valid @NotNull CompletedFile> files) {}

    /** Where to PUT one part. */
    record UploadPartLink(int number, String url) {}

    record UploadPartLinks(List<UploadPartLink> parts, Instant urlsExpireAt) {}

    /**
     * An upload, as My files lists it.
     *
     * @param name as the renter named it
     * @param sizeBytes all its files together
     * @param partSizeBytes every part's size but each file's last, which may be smaller
     * @param pieceSizeBytes every piece's size but each file's last, for an upload sent in pieces; null for one sent in
     *     parts
     * @param lastUsedAt when a session last took it as an input; null if none has
     * @param expiresAt when it's aborted (pending) or deleted (ready): 30 days after its last use, never while a
     *     session that hasn't ended uses it
     */
    record UploadResponse(
            UUID id,
            String name,
            long sizeBytes,
            int fileCount,

            @Schema(allowableValues = {"pending", "ready", "failed", "expired", "deleted"})
            String status,

            long partSizeBytes,
            @Nullable Long pieceSizeBytes,
            Instant createdAt,
            @Nullable Instant completedAt,
            @Nullable Instant lastUsedAt,
            Instant expiresAt) {

        static UploadResponse of(UploadStore.Upload upload) {
            return new UploadResponse(
                    upload.id(),
                    upload.name(),
                    upload.sizeBytes(),
                    upload.fileCount(),
                    UploadService.status(upload),
                    upload.partSizeBytes(),
                    upload.pieceBytes(),
                    upload.createdAt(),
                    upload.completedAt(),
                    upload.lastUsedAt(),
                    upload.expiresAt());
        }
    }

    /**
     * One file of an upload.
     *
     * @param partCount how many parts it's sent in; 0 for an empty file, and for an upload sent in pieces
     * @param done it's complete at its declared size
     * @param pieceCount how many pieces it's sent in; 0 for an empty file, and for an upload sent in parts
     * @param arrivedPieces the numbers of its pieces that storage has: the rest are still to send
     */
    record UploadFileResponse(
            String path, long sizeBytes, int partCount, boolean done, int pieceCount, List<Integer> arrivedPieces) {}

    /** An upload with its files, by path. */
    record UploadDetail(UploadResponse upload, List<UploadFileResponse> files) {}

    record UploadList(
            List<UploadResponse> uploads, @Nullable String nextCursor) {}

    /**
     * {@code purpose} appeal makes it a file for an appeal and support one to send to support: the uploads a suspended
     * account may make (ADR 0053, ADR 0106).
     */
    @RequiresAcceptedTerms
    @OpenToHeldAccounts
    @NeedsKeyScope(KeyScope.FILES_WRITE)
    @PostMapping
    @ApiResponse(
            responseCode = "201",
            description = "The new upload, with its files; ask for each file's part links as it's sent",
            headers = @Header(name = "Location", description = "The upload's URL", schema = @Schema(type = "string")),
            content = @Content(schema = @Schema(implementation = UploadDetail.class)))
    @ApiResponse(
            responseCode = "200",
            description = "A repeat with the same Idempotency-Key: the same upload, as it stands",
            content = @Content(schema = @Schema(implementation = UploadDetail.class)))
    ResponseEntity<UploadDetail> create(
            @AuthenticationPrincipal CurrentUser user,
            @RequestHeader(name = IdempotentRequests.HEADER, required = false) @Nullable String idempotencyKey,
            @Valid @RequestBody CreateUploadRequest request) {
        var key = IdempotentRequests.parseKey(idempotencyKey);
        var specs = request.files().stream()
                .map(file -> new UploadService.FileSpec(file.path(), file.sizeBytes()))
                .toList();
        var forAppeal = "appeal".equals(request.purpose());
        var forSupport = "support".equals(request.purpose());
        if (forSupport) {
            support.checkCreate(user.id(), specs);
        } else {
            appeals.checkCreate(user.id(), forAppeal, specs);
        }
        // An appeal's file and one for support are read whole.
        var inPieces = !forAppeal && !forSupport && "pieces".equals(request.layout());
        var created = uploads.create(user.id(), key, request.name(), specs, inPieces);
        if (forAppeal) {
            appeals.mark(user.id(), created.upload().id());
        }
        if (forSupport) {
            support.mark(user.id(), created.upload().id());
        }
        var body = detail(created.upload());
        return created.created()
                ? ResponseEntity.created(
                                URI.create("/v1/uploads/" + created.upload().id()))
                        .body(body)
                : ResponseEntity.ok(body);
    }

    @OpenToHeldAccounts
    @NeedsKeyScope(KeyScope.FILES_WRITE)
    @PostMapping("/{id}/part-urls")
    UploadPartLinks partUrls(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody PartLinksRequest request) {
        appeals.checkSend(user.id(), id, support.isForSupport(id));
        var links = parts.links(user.id(), id, request.path(), request.partNumbers());
        return new UploadPartLinks(
                links.parts().stream()
                        .map(link -> new UploadPartLink(link.number(), link.url()))
                        .toList(),
                links.expireAt());
    }

    @OpenToHeldAccounts
    @NeedsKeyScope(KeyScope.FILES_WRITE)
    @PostMapping("/{id}/complete")
    UploadDetail complete(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody CompleteUploadRequest request) {
        appeals.checkSend(user.id(), id, support.isForSupport(id));
        return detail(parts.complete(
                user.id(),
                id,
                request.files().stream()
                        .map(file -> new UploadParts.FileParts(
                                file.path(),
                                file.parts().stream()
                                        .map(part -> new SessionStorage.PartEtag(part.number(), part.etag()))
                                        .toList()))
                        .toList()));
    }

    /** Links for up to 100 pieces of an upload sent in pieces, of any of its files. */
    @NeedsKeyScope(KeyScope.FILES_WRITE)
    @PostMapping("/{id}/piece-urls")
    UploadPieceLinks pieceUrls(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody PieceLinksRequest request) {
        var links = pieces.links(
                user.id(),
                id,
                request.pieces().stream()
                        .map(piece -> new UploadPieces.Asked(piece.path(), piece.number(), piece.storedBytes()))
                        .toList());
        return new UploadPieceLinks(
                links.pieces().stream()
                        .map(link -> new UploadPieceLink(
                                link.path(), link.number(), link.url().toString()))
                        .toList(),
                links.expireAt());
    }

    /**
     * Records up to 100 pieces that have been sent: each counts once it's found in storage. The upload is ready once
     * every piece of every file is recorded; recording one again changes nothing.
     */
    @NeedsKeyScope(KeyScope.FILES_WRITE)
    @PostMapping("/{id}/pieces")
    RecordedPieces recordPieces(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody RecordPiecesRequest request) {
        var recorded = pieces.record(
                user.id(),
                id,
                request.pieces().stream()
                        .map(piece -> new UploadPieces.Sent(
                                piece.path(),
                                piece.number(),
                                piece.originalBytes(),
                                piece.storedBytes(),
                                sha256(piece.sha256()),
                                piece.encoding()))
                        .toList());
        return new RecordedPieces(
                UploadService.status(recorded.upload()), recorded.upload().sizeBytes(), recorded.arrivedBytes());
    }

    /** A SHA-256 written as 64 hex digits. */
    private static byte[] sha256(String hex) {
        if (hex.length() != 64 || !hex.chars().allMatch(HexFormat::isHexDigit)) {
            throw ApiProblem.invalid("pieces", "Each sha256 is 64 hex digits.");
        }
        return HexFormat.of().parseHex(hex);
    }

    /** My files: the renter's pending and ready uploads, newest first. */
    @NeedsKeyScope(KeyScope.FILES_READ)
    @GetMapping
    UploadList list(
            @AuthenticationPrincipal CurrentUser user,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE) int limit) {
        var size = Cursors.limit(limit, MAX_PAGE);
        var rows = store.page(user.id(), cursor == null ? null : Cursors.id(cursor), size + 1);
        var page = rows.subList(0, Math.min(size, rows.size()));
        return new UploadList(
                page.stream().map(UploadResponse::of).toList(),
                rows.size() > size ? Cursors.ofId(page.getLast().id()) : null);
    }

    @NeedsKeyScope(KeyScope.FILES_READ)
    @GetMapping("/{id}")
    UploadDetail get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return detail(uploads.owned(user.id(), id));
    }

    @NeedsKeyScope(KeyScope.FILES_WRITE)
    @DeleteMapping("/{id}")
    @ApiResponse(responseCode = "204", description = "Deleted, or already gone")
    ResponseEntity<Void> delete(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        uploads.delete(user.id(), id);
        return ResponseEntity.noContent().build();
    }

    private UploadDetail detail(UploadStore.Upload upload) {
        var arrived = upload.inPieces()
                ? pieceStore.of(upload.id()).stream()
                        .collect(Collectors.groupingBy(
                                UploadPieceStore.Piece::storedPath,
                                Collectors.mapping(UploadPieceStore.Piece::number, Collectors.toList())))
                : Map.<String, List<Integer>>of();
        return new UploadDetail(
                UploadResponse.of(upload),
                files.files(upload.id()).stream()
                        .map(file -> new UploadFileResponse(
                                file.path(),
                                file.sizeBytes(),
                                upload.inPieces() ? 0 : file.partCount(upload.partSizeBytes()),
                                file.done(),
                                upload.inPieces() ? file.partCount(upload.pieceBytes()) : 0,
                                arrived.getOrDefault(file.storedPath(), List.of())))
                        .toList());
    }
}
