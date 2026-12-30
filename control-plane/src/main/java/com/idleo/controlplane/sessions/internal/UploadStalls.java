package com.idleo.controlplane.sessions.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What stops a session whose files are copied while they're uploaded (ADR 0104). Two counts say whose line it is: what
 * has reached storage, and what has reached the laptop. Both moving, however slowly, waits.
 *
 * <ul>
 *   <li>Pieces missing and nothing new in storage for a while ({@link UploadPace#silenceAllowed}): the renter's upload
 *       stopped. The session ends {@code upload_stalled}, its hold released, nothing charged and the laptop freed, with
 *       no mark on it; the pieces stay, so the upload can carry on.
 *   <li>Storage has pieces the laptop hasn't, and it has fetched nothing for {@code sessions.staging-stall-timeout}: the
 *       laptop's download stopped. It's a lost laptop as any other, and the session moves.
 *   <li>Booked before its upload finished and still not running {@code sessions.uploads.preparing-at-most} after: it ends
 *       whichever way is further behind.
 * </ul>
 */
@Component
class UploadStalls {

    /** Why a session whose renter's upload stopped ended; api/endings.json. */
    static final String UPLOAD_STALLED = "upload_stalled";

    /** Why a laptop that stopped fetching its job's files lost it. */
    static final String DOWNLOAD_STALLED = "download_stalled";

    private static final Logger log = LoggerFactory.getLogger(UploadStalls.class);
    private static final int BATCH = 100;

    private final JdbcClient jdbc;
    private final SessionStore store;
    private final SessionService sessions;
    private final SessionHolds holds;
    private final HostLosses losses;
    private final UploadStore uploads;
    private final UploadPieceStore pieces;
    private final UploadPace pace;
    private final UploadProperties properties;
    private final TransactionTemplate transactions;
    private final Duration downloadStall;

    UploadStalls(
            JdbcClient jdbc,
            SessionStore store,
            SessionService sessions,
            SessionHolds holds,
            HostLosses losses,
            UploadStore uploads,
            UploadPieceStore pieces,
            UploadPace pace,
            UploadProperties properties,
            PlatformTransactionManager transactionManager,
            @Value("${sessions.staging-stall-timeout}") Duration downloadStall) {
        this.jdbc = jdbc;
        this.store = store;
        this.sessions = sessions;
        this.holds = holds;
        this.losses = losses;
        this.uploads = uploads;
        this.pieces = pieces;
        this.pace = pace;
        this.properties = properties;
        this.transactions = new TransactionTemplate(transactionManager);
        this.downloadStall = downloadStall;
    }

    /** A session that hasn't run, with an input kept in pieces, and what its current laptop has said. */
    private record Waiting(
            UUID id,
            Instant createdAt,
            Instant stateChangedAt,
            @Nullable Instant progressAt,
            @Nullable Long stagedBytes) {}

    @Scheduled(fixedDelayString = "${sessions.provisioning-sweep-interval}")
    void sweep() {
        try {
            for (var id : waiting()) {
                // Each in its own transaction, so one that can't be judged doesn't hold up the rest.
                try {
                    transactions.executeWithoutResult(status -> judge(id));
                } catch (RuntimeException e) {
                    log.warn("Judging session {}'s upload failed; it's judged again shortly", id, e);
                }
            }
        } catch (RuntimeException e) {
            log.warn("The upload stall sweep failed; it runs again shortly", e);
        }
    }

    private List<UUID> waiting() {
        return jdbc.sql("""
                        select s.id from sessions.sessions s
                        where s.state in ('REQUESTED', 'MATCHED', 'PROVISIONING')
                          and exists (select 1 from sessions.session_inputs i
                                      join sessions.uploads u on u.id = i.upload_id
                                      where i.session_id = s.id and u.piece_bytes is not null)
                        order by s.created_at
                        limit :limit
                        """).param("limit", BATCH).query(UUID.class).list();
    }

    private void judge(UUID sessionId) {
        var session = store.lock(sessionId).orElse(null);
        if (session == null
                || session.state() != SessionState.REQUESTED
                        && session.state() != SessionState.MATCHED
                        && session.state() != SessionState.PROVISIONING) {
            return;
        }
        var waiting = jdbc.sql("""
                        select s.id, s.created_at, s.state_changed_at, a.progress_at, a.staged_bytes
                        from sessions.sessions s
                        left join sessions.attempts a on a.session_id = s.id and a.attempt = s.attempt
                        where s.id = :id
                        """)
                .param("id", sessionId)
                .query((rs, row) -> {
                    var progressAt = rs.getTimestamp("progress_at");
                    return new Waiting(
                            sessionId,
                            rs.getTimestamp("created_at").toInstant(),
                            rs.getTimestamp("state_changed_at").toInstant(),
                            progressAt == null ? null : progressAt.toInstant(),
                            rs.getObject("staged_bytes", Long.class));
                })
                .single();
        var held = session.uploadIds().stream()
                .map(id -> uploads.find(id).orElseThrow())
                .toList();
        var pending = held.stream()
                .filter(upload -> upload.status() == UploadStore.Status.PENDING)
                .toList();
        var now = store.now();
        boolean bookedEarly = held.stream()
                .anyMatch(upload ->
                        upload.completedAt() == null || upload.completedAt().isAfter(waiting.createdAt()));
        boolean provisioning = session.state() == SessionState.PROVISIONING;

        if (bookedEarly && now.isAfter(waiting.createdAt().plus(properties.preparingAtMost()))) {
            long missing = pace.missing(pending);
            long stored = held.stream().mapToLong(UploadStore.Upload::sizeBytes).sum() - missing;
            long fetched = waiting.stagedBytes() == null ? 0 : waiting.stagedBytes();
            if (provisioning && stored - fetched > missing) {
                if (store.transition(sessionId, SessionEvent.START_FAILED, "start_timeout", null, SessionStore.KEEP)
                        == SessionStore.Outcome.APPLIED) {
                    holds.releaseUnlessMetered(sessionId);
                    log.info("Session {} was still copying its files after too long: failed, hold released", sessionId);
                }
            } else if (sessions.cancelled(session, UPLOAD_STALLED)) {
                log.info("Session {}'s upload was too slow to start it in time: ended, hold released", sessionId);
            }
            return;
        }

        if (!pending.isEmpty()) {
            var ids = pending.stream().map(UploadStore.Upload::id).toList();
            var last = pieces.between(ids, Instant.EPOCH, now).last();
            var since = last == null || last.isBefore(waiting.createdAt()) ? waiting.createdAt() : last;
            if (now.isAfter(since.plus(pace.silenceAllowed(pending, since)))) {
                if (sessions.cancelled(session, UPLOAD_STALLED)) {
                    log.info("Session {}'s upload stopped: ended, hold released", sessionId);
                }
                return;
            }
        }

        // Only once the laptop has said it's copying: before that it may be fetching its image, which says nothing.
        if (provisioning && waiting.stagedBytes() != null) {
            var moved = waiting.progressAt() != null && waiting.progressAt().isAfter(waiting.stateChangedAt())
                    ? waiting.progressAt()
                    : waiting.stateChangedAt();
            var cutoff = now.minus(downloadStall);
            if (moved.isAfter(cutoff)) {
                return;
            }
            // What it could have fetched all that while, and hasn't.
            var inPieces = held.stream()
                    .filter(UploadStore.Upload::inPieces)
                    .map(UploadStore.Upload::id)
                    .toList();
            long there = pieces.between(inPieces, Instant.EPOCH, cutoff).bytes()
                    + held.stream()
                            .filter(upload -> !upload.inPieces())
                            .mapToLong(UploadStore.Upload::sizeBytes)
                            .sum();
            if (there > waiting.stagedBytes() && losses.lost(sessionId, DOWNLOAD_STALLED)) {
                log.info("Session {}'s laptop stopped fetching its files: lost", sessionId);
            }
        }
    }
}
