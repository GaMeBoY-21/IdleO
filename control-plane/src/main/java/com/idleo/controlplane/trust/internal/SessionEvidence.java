package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.metering.ChargedMinutes;
import com.idleo.controlplane.sessions.SessionOutcomes;
import com.idleo.controlplane.sessions.SessionSettled;
import com.idleo.controlplane.sessions.SessionTraces;
import com.idleo.controlplane.sessions.SessionTraces.Received;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What says that a session's job ran, apart from what gave it leave to run (its lease) and what it cost (ADR 0093). Once a
 * session is settled, two things are written down for each of its attempts: what object storage received from it and when, by
 * storage's clock, and what the laptop's app said its GPU did in the minutes that were charged.
 *
 * <p>Neither is proof. The app is the host's own to change, and so is what it puts in storage; and a job may honestly print
 * nothing. So {@link #MINUTES} charged minutes or more with nothing at all in storage, or as many the app itself reported at no GPU
 * use, only open an item for a person ({@link AbuseReviews}). Nothing here is read by metering or billing, and nothing
 * here raises, lowers or holds a charge.
 */
@Component
class SessionEvidence {

    static final int MINUTES = 10;
    private static final int AT_ONCE = 20;
    /** Storage is listed for a session this long at most; what couldn't be looked at by then never is. */
    private static final Duration GIVE_UP = Duration.ofDays(3);

    private static final Logger log = LoggerFactory.getLogger(SessionEvidence.class);

    /** One attempt's evidence, looked at once. */
    record Attempt(
            int attempt,
            UUID hostId,
            Received logs,
            Received checkpoints,
            Received outputs,
            int reportedMinutes,
            int chargedMinutes,
            int idleMinutes,
            @Nullable Integer avgUtilPct,
            Instant lookedAt) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final SessionOutcomes outcomes;
    private final SessionTraces traces;
    private final ChargedMinutes minutes;
    private final AbuseReviews reviews;
    private final Clock clock;

    SessionEvidence(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            SessionOutcomes outcomes,
            SessionTraces traces,
            ChargedMinutes minutes,
            AbuseReviews reviews,
            Clock clock) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.outcomes = outcomes;
        this.traces = traces;
        this.minutes = minutes;
        this.reviews = reviews;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(SessionSettled event) {
        jdbc.sql("insert into trust.evidence_due (session_id, since) values (:session, :now) on conflict do nothing")
                .param("session", event.sessionId())
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
    }

    /** Looks at what's due. On two instances at once, each session is still written once. */
    @Scheduled(fixedDelayString = "${trust.evidence.every}", initialDelayString = "${trust.evidence.every}")
    void look() {
        jdbc.sql("delete from trust.evidence_due where since < :before")
                .param("before", Timestamp.from(Instant.now(clock).minus(GIVE_UP)))
                .update();
        var due = jdbc.sql("select session_id from trust.evidence_due order by since limit :most")
                .param("most", AT_ONCE)
                .query(UUID.class)
                .list();
        for (var sessionId : due) {
            try {
                look(sessionId);
            } catch (RuntimeException e) {
                log.warn("What session {} left couldn't be looked at now", sessionId, e);
            }
        }
    }

    private void look(UUID sessionId) {
        var outcome = outcomes.of(sessionId);
        var found = new java.util.ArrayList<Attempt>();
        if (outcome.isPresent()) {
            var now = Instant.now(clock);
            var counted = minutes.of(sessionId).stream()
                    .collect(Collectors.toMap(ChargedMinutes.Attempt::attempt, Function.identity()));
            for (var one : counted.values()) {
                var hostId = outcomes.hostOfAttempt(sessionId, one.attempt()).orElse(null);
                if (hostId == null) {
                    continue;
                }
                var trace = traces.of(sessionId, one.attempt());
                found.add(new Attempt(
                        one.attempt(),
                        hostId,
                        trace.logs(),
                        trace.checkpoints(),
                        trace.outputs(),
                        one.reported(),
                        one.charged(),
                        one.idle(),
                        one.avgUtilPct(),
                        now));
            }
        }
        transactions.executeWithoutResult(status -> {
            for (var attempt : found) {
                if (keep(sessionId, attempt)) {
                    raise(sessionId, outcome.orElseThrow().renterId(), attempt);
                }
            }
            jdbc.sql("delete from trust.evidence_due where session_id = :session")
                    .param("session", sessionId)
                    .update();
        });
    }

    private boolean keep(UUID sessionId, Attempt one) {
        return jdbc.sql("""
                        insert into trust.session_evidence
                            (session_id, attempt, host_id, logs_files, logs_bytes, logs_first, logs_last,
                             checkpoints_files, checkpoints_bytes, checkpoints_first, checkpoints_last,
                             outputs_files, outputs_bytes, outputs_first, outputs_last,
                             reported_minutes, charged_minutes, idle_minutes, avg_util_pct, looked_at)
                        values (:session, :attempt, :host, :logsFiles, :logsBytes, :logsFirst, :logsLast,
                                :checkpointsFiles, :checkpointsBytes, :checkpointsFirst, :checkpointsLast,
                                :outputsFiles, :outputsBytes, :outputsFirst, :outputsLast,
                                :reported, :charged, :idle, :util, :now)
                        on conflict (session_id, attempt) do nothing
                        """)
                        .param("session", sessionId)
                        .param("attempt", one.attempt())
                        .param("host", one.hostId())
                        .param("logsFiles", one.logs().files())
                        .param("logsBytes", one.logs().bytes())
                        .param("logsFirst", timestamp(one.logs().first()))
                        .param("logsLast", timestamp(one.logs().last()))
                        .param("checkpointsFiles", one.checkpoints().files())
                        .param("checkpointsBytes", one.checkpoints().bytes())
                        .param("checkpointsFirst", timestamp(one.checkpoints().first()))
                        .param("checkpointsLast", timestamp(one.checkpoints().last()))
                        .param("outputsFiles", one.outputs().files())
                        .param("outputsBytes", one.outputs().bytes())
                        .param("outputsFirst", timestamp(one.outputs().first()))
                        .param("outputsLast", timestamp(one.outputs().last()))
                        .param("reported", one.reportedMinutes())
                        .param("charged", one.chargedMinutes())
                        .param("idle", one.idleMinutes())
                        .param("util", one.avgUtilPct())
                        .param("now", Timestamp.from(one.lookedAt()))
                        .update()
                == 1;
    }

    /** Every template asks for a GPU, so a job with none in use did something other than what it was booked for. */
    private void raise(UUID sessionId, UUID renterId, Attempt one) {
        if (one.chargedMinutes() >= MINUTES
                && one.logs().files()
                                + one.checkpoints().files()
                                + one.outputs().files()
                        == 0) {
            reviews.raiseAboutLaptop(
                    sessionId,
                    one.attempt(),
                    renterId,
                    one.hostId(),
                    "no_trace",
                    one.chargedMinutes() + " minutes charged, and storage received no log line, checkpoint or output");
        }
        if (one.idleMinutes() >= MINUTES) {
            reviews.raiseAboutLaptop(
                    sessionId,
                    one.attempt(),
                    renterId,
                    one.hostId(),
                    "gpu_idle",
                    one.idleMinutes() + " of " + one.chargedMinutes()
                            + " charged minutes had no GPU use at all, by the laptop's own report");
        }
    }

    /** What's known of the session's attempts, first first; empty until it's settled and looked at. */
    List<Attempt> of(UUID sessionId) {
        return jdbc.sql("select * from trust.session_evidence where session_id = :session order by attempt")
                .param("session", sessionId)
                .query(SessionEvidence::attempt)
                .list();
    }

    /** Whether it's settled and still to be looked at. */
    boolean due(UUID sessionId) {
        return jdbc.sql("select exists (select 1 from trust.evidence_due where session_id = :session)")
                .param("session", sessionId)
                .query(Boolean.class)
                .single();
    }

    private static Attempt attempt(ResultSet rs, int row) throws SQLException {
        return new Attempt(
                rs.getInt("attempt"),
                rs.getObject("host_id", UUID.class),
                received(rs, "logs"),
                received(rs, "checkpoints"),
                received(rs, "outputs"),
                rs.getInt("reported_minutes"),
                rs.getInt("charged_minutes"),
                rs.getInt("idle_minutes"),
                rs.getObject("avg_util_pct", Integer.class),
                rs.getTimestamp("looked_at").toInstant());
    }

    private static Received received(ResultSet rs, String kind) throws SQLException {
        return new Received(
                rs.getInt(kind + "_files"),
                rs.getLong(kind + "_bytes"),
                instant(rs.getTimestamp(kind + "_first")),
                instant(rs.getTimestamp(kind + "_last")));
    }

    private static @Nullable Timestamp timestamp(@Nullable Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static @Nullable Instant instant(@Nullable Timestamp timestamp) {
        return Optional.ofNullable(timestamp).map(Timestamp::toInstant).orElse(null);
    }
}
