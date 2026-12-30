package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import java.net.URL;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The pieces of an upload kept in pieces (ADR 0104): links to PUT them to, and the record of which storage has. A piece
 * counts only once the server has seen its object, of the length said; its SHA-256 is the client's word, which the laptop
 * checks before the piece reaches a job. The upload is ready once every piece of every file is recorded.
 */
@Service
class UploadPieces {

    /** The most piece links, or recorded pieces, in one request. */
    static final int MAX_PIECES = 100;

    private final UploadStore store;
    private final UploadFileStore files;
    private final UploadPieceStore pieces;
    private final UploadService uploads;
    private final SessionStorage storage;
    private final StorageFreeTier freeTier;
    private final UploadProperties properties;
    private final InputArrivals arrivals;
    private final TransactionTemplate transactions;

    UploadPieces(
            UploadStore store,
            UploadFileStore files,
            UploadPieceStore pieces,
            UploadService uploads,
            SessionStorage storage,
            StorageFreeTier freeTier,
            UploadProperties properties,
            InputArrivals arrivals,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.files = files;
        this.pieces = pieces;
        this.uploads = uploads;
        this.storage = storage;
        this.freeTier = freeTier;
        this.properties = properties;
        this.arrivals = arrivals;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /** A piece the client is about to send: of which file, its number, and how long its object will be. */
    record Asked(String path, int number, long storedBytes) {}

    /** A piece and the link to PUT it to. */
    record Link(String path, int number, URL url) {}

    /** Links for some pieces, and when they stop working. */
    record Links(List<Link> pieces, Instant expireAt) {}

    /** A piece the client has sent. */
    record Sent(String path, int number, long originalBytes, long storedBytes, byte[] sha256, String encoding) {}

    /** Where the upload stands after some pieces were recorded. */
    record Recorded(UploadStore.Upload upload, long arrivedBytes) {}

    /** Links for some pieces of the renter's pending upload, each signed for exactly its length. */
    Links links(UUID userId, UUID uploadId, List<Asked> asked) {
        return Objects.requireNonNull(transactions.execute(status -> {
            var upload = owned(userId, store.lock(uploadId));
            pending(upload);
            var byPath = byPath(upload);
            var seen = new HashSet<String>();
            for (var piece : asked) {
                var file = check(upload, byPath, seen, piece.path(), piece.number());
                if (piece.storedBytes() != length(upload, file, piece.number())) {
                    throw invalid("Piece " + piece.number() + " of " + piece.path() + " is "
                            + length(upload, file, piece.number()) + " bytes long.");
                }
            }
            // Each link is a write the client makes, counted before it has the link.
            freeTier.spend(asked.size());
            var ttl = properties.linkTtl();
            var expireAt = uploads.now().plus(ttl);
            return new Links(
                    asked.stream()
                            .map(piece -> new Link(
                                    piece.path(),
                                    piece.number(),
                                    storage.pieceLink(
                                            StorageLayout.uploadPiece(
                                                    upload.id(),
                                                    byPath.get(piece.path()).storedPath(),
                                                    piece.number()),
                                            piece.storedBytes(),
                                            ttl)))
                            .toList(),
                    expireAt);
        }));
    }

    /**
     * Records pieces the client has sent, each found in storage at its length first; recording one again changes
     * nothing. Every laptop preparing a session on the upload is told of the new ones.
     */
    Recorded record(UUID userId, UUID uploadId, List<Sent> sent) {
        var upload = owned(userId, store.find(uploadId));
        if (!upload.inPieces()) {
            throw invalid("This upload keeps each file whole: send it in parts.");
        }
        var byPath = byPath(upload);
        var seen = new HashSet<String>();
        var given = new ArrayList<UploadPieceStore.Piece>();
        for (var piece : sent) {
            var file = check(upload, byPath, seen, piece.path(), piece.number());
            long length = length(upload, file, piece.number());
            if (!UploadPieceStore.PLAIN.equals(piece.encoding())
                    || piece.originalBytes() != length
                    || piece.storedBytes() != length
                    || piece.sha256().length != 32) {
                throw invalid("Piece " + piece.number() + " of " + piece.path() + " must be " + length
                        + " bytes, stored as they are, with their SHA-256.");
            }
            given.add(new UploadPieceStore.Piece(
                    uploadId,
                    file.storedPath(),
                    piece.number(),
                    piece.originalBytes(),
                    piece.storedBytes(),
                    piece.sha256(),
                    piece.encoding(),
                    uploads.now()));
        }
        var known = pieces.of(uploadId).stream().collect(Collectors.toMap(piece -> key(piece), Function.identity()));
        var fresh =
                given.stream().filter(piece -> !known.containsKey(key(piece))).toList();
        requireInStorage(fresh);
        return Objects.requireNonNull(transactions.execute(status -> keep(userId, uploadId, given)));
    }

    private Recorded keep(UUID userId, UUID uploadId, List<UploadPieceStore.Piece> given) {
        var upload = owned(userId, store.lock(uploadId));
        var recorded = pieces.of(uploadId).stream().collect(Collectors.toMap(piece -> key(piece), Function.identity()));
        var fresh = new ArrayList<UploadPieceStore.Piece>();
        for (var piece : given) {
            var before = recorded.get(key(piece));
            if (before != null) {
                if (!java.util.Arrays.equals(before.sha256(), piece.sha256())) {
                    throw invalid("A piece was already sent with other contents: start a new upload.");
                }
            } else {
                fresh.add(piece);
            }
        }
        // A ready upload has every piece, so there's nothing new to say of one.
        if (!fresh.isEmpty()) {
            pending(upload);
            fresh.forEach(pieces::insert);
            var all = pieces.of(uploadId);
            var count = all.stream()
                    .collect(Collectors.groupingBy(UploadPieceStore.Piece::storedPath, Collectors.counting()));
            var now = uploads.now();
            boolean complete = true;
            for (var file : files.files(uploadId)) {
                boolean whole = count.getOrDefault(file.storedPath(), 0L) == file.partCount(upload.pieceBytes());
                if (whole && !file.done()) {
                    files.completed(file, now);
                }
                complete &= whole;
            }
            if (complete) {
                store.finish(uploadId, UploadStore.Status.READY, now, now.plus(properties.readyTtl()));
                if (store.inUse(uploadId)) {
                    store.lastUsed(uploadId, now);
                }
            }
            arrivals.landed(uploadId, fresh);
        }
        return new Recorded(store.find(uploadId).orElseThrow(), pieces.arrivedBytes(uploadId));
    }

    /** Each must be in storage, at its length: a HEAD apiece, all at once, so a full batch takes no longer than one. */
    private void requireInStorage(List<UploadPieceStore.Piece> sent) {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var sizes = sent.stream()
                    .map(piece -> executor.submit(() -> storage.size(
                            StorageLayout.uploadPiece(piece.uploadId(), piece.storedPath(), piece.number()))))
                    .toList();
            for (int i = 0; i < sent.size(); i++) {
                var piece = sent.get(i);
                if (sizes.get(i).get().orElse(-1L) != piece.storedBytes()) {
                    throw invalid("Piece " + piece.number() + " of " + piece.storedPath()
                            + " isn't in storage at its length: send it again.");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while looking for pieces in storage", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Storage couldn't be asked about a piece", e.getCause());
        }
    }

    private static UploadStore.Upload owned(UUID userId, java.util.Optional<UploadStore.Upload> upload) {
        return upload.filter(found -> found.userId().equals(userId))
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "No such upload."));
    }

    private static void pending(UploadStore.Upload upload) {
        if (!upload.inPieces()) {
            throw invalid("This upload keeps each file whole: send it in parts.");
        }
        if (upload.status() != UploadStore.Status.PENDING) {
            throw ApiProblem.of(
                    Problem.UPLOAD_NOT_READY,
                    "Only a pending upload takes pieces; this one is " + UploadService.status(upload) + ".");
        }
    }

    private Map<String, UploadFileStore.UploadFile> byPath(UploadStore.Upload upload) {
        return files.files(upload.id()).stream()
                .collect(Collectors.toMap(UploadFileStore.UploadFile::path, Function.identity()));
    }

    private static UploadFileStore.UploadFile check(
            UploadStore.Upload upload,
            Map<String, UploadFileStore.UploadFile> byPath,
            HashSet<String> seen,
            String path,
            int number) {
        var file = byPath.get(path);
        if (file == null) {
            throw ApiProblem.invalid("pieces", path + " isn't a file of this upload.");
        }
        if (!upload.inPieces()) {
            throw invalid("This upload keeps each file whole: send it in parts.");
        }
        if (number < 1 || number > file.partCount(upload.pieceBytes()) || !seen.add(number + " " + path)) {
            throw ApiProblem.invalid(
                    "pieces",
                    "must be different pieces, " + path + " having " + file.partCount(upload.pieceBytes()) + ".");
        }
        return file;
    }

    /** How long piece {@code number} of {@code file} is: the piece size, or what's left for the last. */
    private static long length(UploadStore.Upload upload, UploadFileStore.UploadFile file, int number) {
        long pieceBytes = upload.pieceBytes();
        return Math.min(pieceBytes, file.sizeBytes() - (number - 1) * pieceBytes);
    }

    private static String key(UploadPieceStore.Piece piece) {
        return piece.number() + " " + piece.storedPath();
    }

    private static ApiProblem invalid(String detail) {
        return ApiProblem.of(Problem.UPLOAD_PARTS_INVALID, detail);
    }
}
