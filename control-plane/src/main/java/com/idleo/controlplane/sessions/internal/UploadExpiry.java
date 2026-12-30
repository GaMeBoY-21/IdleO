package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.RetentionRule;
import java.time.Instant;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Expires uploads (ADR 0019, ADR 0022): a pending one is aborted a day after it was opened, and a ready one is deleted
 * 30 days after a session last used it (30 days after it was completed, if none has), but neither while a session that
 * hasn't ended uses it; that one goes at a later run, once its session has ended. Every file of it goes. It is the
 * {@code uploads} retention rule (ADR 0037), run daily with the others, and one instance at a time, under an advisory
 * lock, like the wallet check.
 */
@Component
class UploadExpiry implements RetentionRule {

    /** The advisory lock key: "uplexpir" in ASCII. */
    static final long LOCK_KEY = 0x75706c6578706972L;

    private static final Logger log = LoggerFactory.getLogger(UploadExpiry.class);
    private static final int BATCH = 100;

    private final UploadStore store;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final UploadBytes bytes;

    UploadExpiry(UploadStore store, JdbcClient jdbc, PlatformTransactionManager transactionManager, UploadBytes bytes) {
        this.store = store;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.bytes = bytes;
    }

    @Override
    public String name() {
        return "uploads";
    }

    @Override
    public long apply(Instant now) {
        return expire(now);
    }

    /** Expires what's due at {@code now}; how many it expired. */
    int expire(Instant now) {
        return Objects.requireNonNull(transactions.execute(tx -> {
            Boolean locked = jdbc.sql("select pg_try_advisory_xact_lock(:key)")
                    .param("key", LOCK_KEY)
                    .query(Boolean.class)
                    .single();
            if (!Boolean.TRUE.equals(locked)) {
                return 0;
            }
            int expired = 0;
            for (var upload : store.expired(now, BATCH)) {
                // A pending one in pieces can be a session's input too: booked while it was still arriving (ADR 0104).
                if (store.inUse(upload.id())) {
                    continue;
                }
                bytes.remove(upload);
                store.finish(upload.id(), UploadStore.Status.EXPIRED, upload.completedAt(), now);
                expired++;
                log.info("Upload {} expired ({})", upload.id(), UploadService.status(upload));
            }
            return expired;
        }));
    }
}
