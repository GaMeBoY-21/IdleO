package com.idleo.controlplane.sessions.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Empties a removed upload's folder once more, after every link signed for its pieces has expired (ADR 0104): a link
 * handed out before the upload was deleted or erased can't leave a piece behind.
 */
@Component
class UploadPurges {

    private static final Logger log = LoggerFactory.getLogger(UploadPurges.class);
    private static final int BATCH = 50;

    private final JdbcClient jdbc;
    private final SessionStorage storage;
    private final TransactionTemplate transactions;
    private final Clock clock;

    UploadPurges(JdbcClient jdbc, SessionStorage storage, PlatformTransactionManager transactionManager, Clock clock) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "PT1M")
    void sweep() {
        try {
            purge(Instant.now(clock));
        } catch (RuntimeException e) {
            log.warn("Emptying removed uploads' folders failed; it runs again shortly", e);
        }
    }

    /** Empties what's due at {@code now}; how many folders. */
    int purge(Instant now) {
        var purged = transactions.execute(status -> {
            var due = jdbc.sql("""
                            select upload_id from sessions.upload_purges where purge_after <= :now
                            order by purge_after limit :limit for update skip locked
                            """)
                    .param("now", Timestamp.from(now))
                    .param("limit", BATCH)
                    .query(UUID.class)
                    .list();
            for (var uploadId : due) {
                storage.deletePrefix(StorageLayout.uploadPrefix(uploadId));
                jdbc.sql("delete from sessions.upload_purges where upload_id = :id")
                        .param("id", uploadId)
                        .update();
            }
            return due.size();
        });
        return purged == null ? 0 : purged;
    }
}
