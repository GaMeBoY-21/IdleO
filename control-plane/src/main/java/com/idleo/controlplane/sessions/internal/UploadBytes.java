package com.idleo.controlplane.sessions.internal;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The one place that turns an upload into bytes (ADR 0104): whether a file is one object or many pieces, reading some of
 * it, handing its owner links to it and deleting it go through here, so nothing else needs to know how it's kept.
 */
@Component
class UploadBytes {

    /** A link already signed may start a slow PUT just before it expires. */
    private static final Duration AFTER_LINKS = Duration.ofMinutes(10);

    private final SessionStorage storage;
    private final UploadFileStore files;
    private final UploadProperties properties;
    private final JdbcClient jdbc;
    private final Clock clock;

    UploadBytes(
            SessionStorage storage, UploadFileStore files, UploadProperties properties, JdbcClient jdbc, Clock clock) {
        this.storage = storage;
        this.files = files;
        this.properties = properties;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** {@code length} bytes of a complete file from {@code from}; both must be inside it. */
    byte[] read(UploadStore.Upload upload, UploadFileStore.UploadFile file, long from, int length) {
        if (!upload.inPieces()) {
            return storage.readRange(file.objectKey(), from, length);
        }
        long pieceBytes = upload.pieceBytes();
        var read = new ByteArrayOutputStream(length);
        while (read.size() < length) {
            long at = from + read.size();
            int number = Math.toIntExact(at / pieceBytes) + 1;
            long within = at % pieceBytes;
            int take = (int) Math.min(length - read.size(), pieceBytes - within);
            var bytes =
                    storage.readRange(StorageLayout.uploadPiece(upload.id(), file.storedPath(), number), within, take);
            if (bytes.length != take) {
                throw new IllegalStateException("A piece of upload " + upload.id() + " is shorter than recorded");
            }
            read.writeBytes(bytes);
        }
        return read.toByteArray();
    }

    /**
     * Links that download a complete file for {@code ttl}: one for a file kept whole, one a piece, in order, for one kept
     * in pieces (its bytes are theirs, one after another); none for a file that isn't complete, or an empty one in pieces.
     */
    List<URL> downloads(UploadStore.Upload upload, UploadFileStore.UploadFile file, Duration ttl) {
        if (!file.done()) {
            return List.of();
        }
        if (!upload.inPieces()) {
            return List.of(storage.downloadLink(file.objectKey(), ttl));
        }
        return IntStream.rangeClosed(1, file.partCount(upload.pieceBytes()))
                .mapToObj(number ->
                        storage.downloadLink(StorageLayout.uploadPiece(upload.id(), file.storedPath(), number), ttl))
                .toList();
    }

    /**
     * Aborts what's open and deletes what's stored: for delete, expiry, failure and erasure. A piece's link signed before
     * this could still put an object there, so the folder is emptied once more after the last one has expired
     * ({@link UploadPurges}).
     */
    void remove(UploadStore.Upload upload) {
        if (upload.inPieces()) {
            storage.deletePrefix(upload.prefix());
            purgeAgain(upload.id());
            return;
        }
        for (var file : files.files(upload.id())) {
            if (file.multipartId() != null) {
                storage.abortMultipart(file.objectKey(), file.multipartId());
            }
            if (file.done()) {
                storage.delete(file.objectKey());
            }
        }
    }

    /** Empties the folder again once every link signed for it has expired. */
    void purgeAgain(UUID uploadId) {
        var after = Instant.now(clock).plus(properties.linkTtl()).plus(AFTER_LINKS);
        jdbc.sql("""
                        insert into sessions.upload_purges (upload_id, purge_after) values (:id, :after)
                        on conflict (upload_id) do update set purge_after = excluded.purge_after
                        """)
                .param("id", uploadId)
                .param("after", Timestamp.from(after))
                .update();
    }
}
