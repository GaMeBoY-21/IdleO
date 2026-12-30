package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.sessions.SupportFiles;
import java.net.URL;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Files sent to support (ADR 0106), through the same upload path as any other: one file of at most {@value #MOST_BYTES}
 * bytes, at most {@value #MOST_IN_A_DAY} a day, and a suspended account may send them. Support reads the file, keeps its
 * own checked copy and deletes the upload.
 */
@Component
class SupportUploads implements SupportFiles {

    static final long MOST_BYTES = 5L * 1024 * 1024;
    static final int MOST_IN_A_DAY = 12;
    private static final String PREFIX = "support/";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final UploadStore uploads;
    private final UploadFileStore files;
    private final UploadBytes bytes;
    private final UploadService service;
    private final SessionStorage storage;

    SupportUploads(
            JdbcClient jdbc,
            Clock clock,
            UploadStore uploads,
            UploadFileStore files,
            UploadBytes bytes,
            UploadService service,
            SessionStorage storage) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.uploads = uploads;
        this.files = files;
        this.bytes = bytes;
        this.service = service;
        this.storage = storage;
    }

    /** Before one is made. */
    void checkCreate(UUID user, List<UploadService.FileSpec> specs) {
        if (specs.size() != 1) {
            throw ApiProblem.invalid("files", "Send one file at a time.");
        }
        if (specs.getFirst().sizeBytes() > MOST_BYTES) {
            throw ApiProblem.invalid("files", "A file for support is at most 5 MB.");
        }
        long recent = jdbc.sql(
                        "select count(*) from sessions.support_uploads where user_id = :user and created_at > :since")
                .param("user", user)
                .param("since", Timestamp.from(clock.instant().minus(Duration.ofDays(1))))
                .query(Long.class)
                .single();
        if (recent >= MOST_IN_A_DAY) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "You've sent support a lot of files today. Try tomorrow.");
        }
    }

    void mark(UUID user, UUID upload) {
        jdbc.sql("""
                        insert into sessions.support_uploads (upload_id, user_id, created_at)
                        values (:upload, :user, :now) on conflict do nothing
                        """)
                .param("upload", upload)
                .param("user", user)
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    boolean isForSupport(UUID upload) {
        return jdbc.sql("select count(*) from sessions.support_uploads where upload_id = :upload")
                        .param("upload", upload)
                        .query(Long.class)
                        .single()
                > 0;
    }

    @Override
    public Optional<Uploaded> uploaded(UUID user, UUID upload) {
        return uploads.find(upload)
                .filter(found -> found.userId().equals(user) && found.status() == UploadStore.Status.READY)
                .filter(found -> isForSupport(upload))
                .flatMap(found -> {
                    var stored = files.files(upload);
                    if (stored.size() != 1 || stored.getFirst().sizeBytes() > MOST_BYTES) {
                        return Optional.empty();
                    }
                    var file = stored.getFirst();
                    var name = file.path().substring(file.path().lastIndexOf('/') + 1);
                    var whole = file.sizeBytes() == 0
                            ? new byte[0]
                            : bytes.read(found, file, 0, Math.toIntExact(file.sizeBytes()));
                    return Optional.of(new Uploaded(name, whole));
                });
    }

    @Override
    public void discard(UUID user, UUID upload) {
        service.delete(user, upload);
    }

    @Override
    public void keep(String key, byte[] content, String contentType) {
        storage.write(checked(key), content, contentType);
    }

    @Override
    public URL download(String key, String name, Duration ttl) {
        return storage.downloadLink(checked(key), name.replaceAll("[^A-Za-z0-9._ -]", "_"), ttl);
    }

    @Override
    public void remove(String key) {
        storage.delete(checked(key));
    }

    private static String checked(String key) {
        if (!key.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Support's files are under " + PREFIX);
        }
        return key;
    }
}
