package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.agentgateway.SessionReconciliation;
import com.idleo.controlplane.sessions.SessionRequested;
import gpu.agent.v1.Session.RunningSession;
import gpu.agent.v1.Session.StopReason;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Lost hosts (ADR 0016). A host is lost when the attempt's lease has
 * lapsed (and the transit allowance passed, so the agent has certainly stopped), when its agent reports it
 * fenced or stopped the attempt, or when it reconnects without it. The session moves to HOST_LOST, then back
 * to the scheduler as its next attempt, keeping its one hold; the scheduler books it as before, and the new
 * attempt resumes from the newest complete checkpoint. After the configured number of lost attempts it
 * fails with {@code host_lost_repeatedly} instead.
 *
 * <p>Reconciliation on reconnect also lives here: a session this host should be running that its Hello
 * doesn't list is lost at once, and one it lists that the control plane has moved on from gets a
 * StopSession with reason SUPERSEDED.
 */
@Component
class HostLosses implements SessionReconciliation {

    private static final Logger log = LoggerFactory.getLogger(HostLosses.class);
    private static final int BATCH = 50;
    static final String DAMAGED = "resume_checkpoint_damaged";

    private static final String NOT_DOWNLOADED = "resume_checkpoint_missing";
    /** A job that couldn't carry on from what it saved, twice, or had nothing older to carry on from. */
    static final String RESUME_FAILED = "resume_failed";
    /** A job that saved nothing and may not start again, when its laptop is lost. */
    static final String LOST_UNSAVED = "host_lost_unsaved";
    /** Lost attempts that say nothing against the laptop (ADR 0095). */
    static final List<String> NOT_THE_HOSTS = List.of(RESUME_FAILED, "checkpoint_damaged");
    /** Why a session ends when its laptop is lost and its renter chose to stop. */
    static final String LOST_AND_STOPPED = "host_lost_stopped";

    /** Failures of a job carrying on that may be its checkpoint's doing; {@link #DAMAGED} certainly is. */
    private static final List<String> RESUME_FAILURES =
            List.of("job_failed", "out_of_memory", "oom_killed", NOT_DOWNLOADED, DAMAGED);

    /** How long after it started running a failure still counts as one at its start. */
    private static final Duration AT_ITS_START = Duration.ofMinutes(10);

    private final Checkpoints checkpoints;
    private final SessionStore store;
    private final InputArrivals arrivals;
    private final SessionStops stops;
    private final SessionHolds holds;
    private final ApplicationEventPublisher events;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final LeaseProperties leases;
    private final MeterRegistry meters;
    private final int maxLostAttempts;

    HostLosses(
            Checkpoints checkpoints,
            SessionStore store,
            SessionStops stops,
            SessionHolds holds,
            ApplicationEventPublisher events,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            LeaseProperties leases,
            MeterRegistry meters,
            @Value("${sessions.max-lost-attempts}") int maxLostAttempts,
            InputArrivals arrivals) {
        this.checkpoints = checkpoints;
        this.store = store;
        this.stops = stops;
        this.holds = holds;
        this.events = events;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.leases = leases;
        this.meters = meters;
        this.maxLostAttempts = maxLostAttempts;
        this.arrivals = arrivals;
    }

    /** Sessions whose lease lapsed more than the transit allowance ago. Safe with several instances. */
    @Scheduled(fixedDelayString = "${sessions.leases.lapse-sweep-every}")
    void sweep() {
        try {
            transactions.executeWithoutResult(tx -> {
                var lapsed = jdbc.sql("""
                                select id from sessions.sessions
                                where state in ('PROVISIONING', 'RUNNING') and lease_expires_at <= :before
                                order by lease_expires_at
                                limit :limit
                                for update skip locked
                                """)
                        .param("before", Timestamp.from(store.now().minus(leases.transitAllowance())))
                        .param("limit", BATCH)
                        .query(UUID.class)
                        .list();
                lapsed.forEach(sessionId -> lost(sessionId, "lease_lapsed"));
            });
        } catch (RuntimeException e) {
            log.warn("The lapsed-lease sweep failed; it runs again shortly", e);
        }
    }

    /**
     * The session's current attempt lost its host, for {@code reason}: HOST_LOST, then REQUESTED as the next
     * attempt, or FAILED after too many. False, changing nothing, unless it was PROVISIONING or RUNNING.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean lost(UUID sessionId, String reason) {
        var session = store.lock(sessionId).orElse(null);
        if (session == null
                || store.transition(sessionId, SessionEvent.LEASE_LAPSED, reason, null, SessionStore.KEEP)
                        != SessionStore.Outcome.APPLIED) {
            return false;
        }
        lostAttempt(session, reason);
        if (session.choice().stopsIfLost()) {
            // Its renter chose to stop rather than move to another laptop (ADR 0087): what it saved stays theirs.
            end(session, LOST_AND_STOPPED);
            log.info("Session {} lost host {} ({}): stopped, as its renter chose", sessionId, session.hostId(), reason);
            return true;
        }
        if (session.startedAt() != null
                && !session.choice().mayStartAgain()
                && !checkpoints.any(sessionId, session.attempt())) {
            // Nothing to carry on from, and it may not run from the beginning a second time (ADR 0095).
            end(session, LOST_UNSAVED);
            log.info("Session {} lost host {} ({}) with nothing saved: ended", sessionId, session.hostId(), reason);
            return true;
        }
        if (session.attempt() >= maxLostAttempts) {
            end(session, "host_lost_repeatedly");
            log.warn("Session {} lost its host on attempt {} ({}): failed", sessionId, session.attempt(), reason);
            return true;
        }
        rematch(session);
        log.info(
                "Session {} lost host {} on attempt {} ({}); matching attempt {}",
                sessionId,
                session.hostId(),
                session.attempt(),
                reason,
                session.attempt() + 1);
        return true;
    }

    /** What became of a failure of an attempt that was carrying on. */
    enum ResumeFailure {
        /** Not one: the job failed as any job does. */
        NOT_ONE,
        /** It tries again from the checkpoint before, on whatever laptop takes it. */
        TRIES_AGAIN,
        /** It doesn't: the session fails with {@link #RESUME_FAILED}. */
        GIVES_UP
    }

    /**
     * A job that failed at its start on the checkpoint it was carrying on from tries once from the one before it, and
     * one whose checkpoint was damaged carries on from the one before it, whenever there is one (ADR 0095). The failed
     * try's minutes are given back, as a lost attempt's are. Never a loop: one retry a session, a damaged checkpoint
     * is set aside for good, and the limit on lost attempts holds. A checkpoint the laptop couldn't download is whole as
     * far as anyone knows, so it isn't set aside: the one retry takes it again.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    ResumeFailure resumeFailed(UUID sessionId, String code) {
        if (!RESUME_FAILURES.contains(code)) {
            return ResumeFailure.NOT_ONE;
        }
        var session = store.lock(sessionId).orElse(null);
        if (session == null
                || (session.state() != SessionState.PROVISIONING && session.state() != SessionState.RUNNING)) {
            return ResumeFailure.NOT_ONE;
        }
        record Resumed(Integer attempt, Integer seq, Instant runningAt) {}
        var resumed = jdbc.sql("""
                        select resume_from_attempt, resume_from_seq, running_at from sessions.attempts
                        where session_id = :id and attempt = :attempt and resume_from_seq is not null
                        """)
                .param("id", sessionId)
                .param("attempt", session.attempt())
                .query((rs, n) -> new Resumed(
                        rs.getInt("resume_from_attempt"),
                        rs.getInt("resume_from_seq"),
                        rs.getTimestamp("running_at") == null
                                ? null
                                : rs.getTimestamp("running_at").toInstant()))
                .optional()
                .orElse(null);
        boolean damaged = DAMAGED.equals(code);
        if (resumed == null
                || (resumed.runningAt() != null
                        && resumed.runningAt().plus(AT_ITS_START).isBefore(store.now()))
                || checkpoints.newest(sessionId, session.attempt()).isPresent()) {
            return ResumeFailure.NOT_ONE;
        }
        boolean retried = jdbc.sql("""
                        select exists (select 1 from sessions.attempts where session_id = :id and lost_reason = :reason)
                        """)
                .param("id", sessionId)
                .param("reason", RESUME_FAILED)
                .query(Boolean.class)
                .single();
        if (!NOT_DOWNLOADED.equals(code)) {
            checkpoints.setAside(sessionId, resumed.attempt(), resumed.seq(), damaged ? "damaged" : RESUME_FAILED);
        }
        if ((!damaged && retried)
                || session.attempt() >= maxLostAttempts
                || (!session.choice().mayStartAgain() && !checkpoints.any(sessionId, session.attempt() - 1))) {
            return ResumeFailure.GIVES_UP;
        }
        var reason = damaged ? "checkpoint_damaged" : RESUME_FAILED;
        if (store.transition(sessionId, SessionEvent.LEASE_LAPSED, reason, null, SessionStore.KEEP)
                != SessionStore.Outcome.APPLIED) {
            return ResumeFailure.NOT_ONE;
        }
        lostAttempt(session, reason);
        rematch(session);
        log.info(
                "Session {} attempt {} couldn't carry on from checkpoint {} ({}); matching attempt {}",
                sessionId,
                session.attempt(),
                resumed.seq(),
                code,
                session.attempt() + 1);
        return ResumeFailure.TRIES_AGAIN;
    }

    private void lostAttempt(SessionStore.Session session, String reason) {
        store.endAttempt(session.id(), session.attempt());
        jdbc.sql("update sessions.attempts set lost_reason = :reason where session_id = :id and attempt = :attempt")
                .param("reason", reason)
                .param("id", session.id())
                .param("attempt", session.attempt())
                .update();
        meters.counter("sessions.hosts.lost", "reason", reason).increment();
    }

    private void end(SessionStore.Session session, String code) {
        store.transition(session.id(), SessionEvent.LOST_REPEATEDLY, code, null, SessionStore.KEEP);
        jdbc.sql("update sessions.sessions set error_code = :code where id = :id")
                .param("code", code)
                .param("id", session.id())
                .update();
        holds.releaseUnlessMetered(session.id());
    }

    private void rematch(SessionStore.Session session) {
        store.transition(session.id(), SessionEvent.REMATCH, "rematch", null, SessionStore.CLEAR);
        jdbc.sql("update sessions.sessions set attempt = attempt + 1, lease_expires_at = null where id = :id")
                .param("id", session.id())
                .update();
        events.publishEvent(new SessionRequested(session.id()));
    }

    @Override
    public void reconcile(UUID hostId, List<RunningSession> running, Instant connectedAt) {
        var listed = new HashMap<UUID, Integer>();
        for (var session : running) {
            try {
                listed.put(UUID.fromString(session.getSessionId()), session.getAttempt());
            } catch (IllegalArgumentException e) {
                log.warn("Host {} listed a running session with an invalid id; ignored", hostId);
            }
        }
        transactions.executeWithoutResult(tx -> {
            record Started(UUID id, int attempt) {}
            var ours = jdbc.sql("""
                            select s.id, s.attempt
                            from sessions.sessions s
                            join sessions.attempts a on a.session_id = s.id and a.attempt = s.attempt
                            where s.host_id = :hostId and s.state in ('PROVISIONING', 'RUNNING')
                              and a.start_delivered_at < :connectedAt
                            """)
                    .param("hostId", hostId)
                    .param("connectedAt", Timestamp.from(connectedAt))
                    .query((rs, n) -> new Started(rs.getObject("id", UUID.class), rs.getInt("attempt")))
                    .list();
            for (var session : ours) {
                var attempt = listed.get(session.id());
                if (attempt == null || attempt != session.attempt()) {
                    lost(session.id(), "missing_after_reconnect");
                }
            }
            listed.forEach((sessionId, attempt) -> {
                var current = store.find(sessionId)
                        .filter(session -> hostId.equals(session.hostId())
                                && session.attempt() == attempt
                                && (session.state() == SessionState.PROVISIONING
                                        || session.state() == SessionState.RUNNING
                                        || session.state() == SessionState.FINISHING))
                        .isPresent();
                if (!current) {
                    stops.queue(hostId, sessionId, attempt, StopReason.STOP_REASON_SUPERSEDED);
                    log.info("Host {} still runs session {} attempt {}; told to stop it", hostId, sessionId, attempt);
                }
            });
            // Whatever it missed while away of the files still arriving (ADR 0104).
            arrivals.again(hostId);
        });
    }
}
