package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.identity.AuditTrail;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Lists a development stack's real bucket for {@link StorageFreeTier}: at the first start, once a day, and every two minutes
 * while a session that writes to it hasn't ended, since an agent writes with a grant of its own and we only see what's there.
 * Over the limit, running sessions are stopped before their files can pass the free tier.
 */
@Component
class StorageFreeTierListing {

    private static final Logger log = LoggerFactory.getLogger(StorageFreeTierListing.class);
    private static final Duration AT_LEAST_EVERY = Duration.ofDays(1);

    /** An agent sends a larger file in parts of this size (agent/jobcore, storage.rs), each a write. */
    private static final long AGENT_PART = 16L * 1024 * 1024;

    private final StorageFreeTier freeTier;
    private final SessionStorage storage;
    private final UploadStore uploads;
    private final SessionForceStops stops;
    private final JdbcClient jdbc;
    private final OneAtATime oneAtATime;
    private final TransactionTemplate transactions;
    private final Clock clock;

    /** Whether a session was going at the last turn: one more listing after the last has ended finds its outputs. */
    private boolean wasWriting;

    StorageFreeTierListing(
            StorageFreeTier freeTier,
            SessionStorage storage,
            UploadStore uploads,
            SessionForceStops stops,
            JdbcClient jdbc,
            OneAtATime oneAtATime,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.freeTier = freeTier;
        this.storage = storage;
        this.uploads = uploads;
        this.stops = stops;
        this.jdbc = jdbc;
        this.oneAtATime = oneAtATime;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "PT2M", initialDelayString = "PT0S")
    void turn() {
        if (!freeTier.on()) {
            return;
        }
        try {
            boolean writing = jdbc.sql("select exists (select 1 from sessions.sessions where state not in ("
                            + UploadStore.FINAL_STATES + "))")
                    .query(Boolean.class)
                    .single();
            var last = freeTier.lastListed();
            boolean due = last.isEmpty() || !clock.instant().isBefore(last.get().plus(AT_LEAST_EVERY));
            if (due || writing || wasWriting) {
                oneAtATime.run("storage-free-tier", () -> list(last.orElse(Instant.EPOCH)));
            }
            wasWriting = writing;
            if (freeTier.over()) {
                stopRunning();
            }
        } catch (RuntimeException e) {
            log.warn("Counting test storage failed; it runs again in two minutes", e);
        }
    }

    private void list(Instant since) {
        var at = clock.instant();
        var ours = new HashSet<String>();
        var gone = new HashSet<String>();
        jdbc.sql("select id::text, status, size_bytes from sessions.uploads where status in ('pending', 'ready')")
                .query(rs -> {
                    ours.add(rs.getString(1));
                    // Empty files in pieces have no objects at all.
                    if (rs.getString(2).equals("ready") && rs.getLong(3) > 0) {
                        gone.add(rs.getString(1));
                    }
                });
        long other = 0;
        long writes = 0;
        for (var object : storage.list("")) {
            var parts = object.key().split("/", 3);
            if (parts[0].equals("uploads")) {
                // Its writes were counted as its links were signed; its bytes are the upload's own, if we still have
                // it.
                if (parts.length > 1 && !ours.contains(parts[1])) {
                    other += object.size();
                }
                gone.remove(parts.length > 1 ? parts[1] : "");
                continue;
            }
            other += object.size();
            if (object.lastModified().isAfter(since) && !since.equals(Instant.EPOCH)) {
                writes += object.size() <= AGENT_PART ? 1 : object.size() / AGENT_PART + 3;
            }
        }
        freeTier.listed(other, writes, at);
        // The bucket deletes by a file's age, whenever it was last used: My files shouldn't offer what it has deleted.
        gone.forEach(id -> transactions.executeWithoutResult(status -> uploads.lock(UUID.fromString(id))
                .filter(upload -> upload.status() == UploadStore.Status.READY)
                .ifPresent(
                        upload -> uploads.finish(upload.id(), UploadStore.Status.EXPIRED, upload.completedAt(), at))));
    }

    private void stopRunning() {
        for (var session : jdbc.sql("select id from sessions.sessions where state = 'RUNNING'")
                .query(UUID.class)
                .list()) {
            log.warn("Test storage is over its limit; stopping session {}", session);
            stops.stop(session, "Test storage is full", AuditTrail.Actor.system("test storage's limit"));
        }
    }
}
