package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.sessions.SessionOutcomes;
import com.idleo.controlplane.sessions.SessionTraces;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * What says that a session's job ran, for its page in the console (ADR 0093): one of the three things that page keeps apart,
 * beside what gave the job leave to run and what it cost.
 */
@RestController
@ConditionalOnWebApplication
class AdminEvidenceController {

    /** What storage received of one kind, and when the first and the last of it arrived, by storage's clock. */
    record EvidenceReceived(
            int files,
            long bytes,
            @Nullable Instant first,
            @Nullable Instant last) {

        static EvidenceReceived of(SessionTraces.Received received) {
            return new EvidenceReceived(received.files(), received.bytes(), received.first(), received.last());
        }
    }

    /**
     * One attempt that reported minutes: what storage received from it, and what the laptop's own app said: how many minutes, how
     * many of the charged ones had no GPU use at all, and the GPU use on average.
     */
    record EvidenceAttempt(
            int attempt,
            UUID hostId,
            EvidenceReceived logs,
            EvidenceReceived checkpoints,
            EvidenceReceived outputs,
            int reportedMinutes,
            int chargedMinutes,
            int idleMinutes,
            @Nullable Integer avgGpuPercent) {}

    /**
     * Our own test job, when the session is one: {@code seconds} from its first second to its answer in storage, which a GPU of
     * that model needs under {@code limitSeconds} for, and what was wrong with it.
     */
    record EvidenceTestJob(
            @Schema(allowableValues = {"booked", "passed", "failed", "no_answer"})
            String state,

            boolean beforeOpening,
            int limitSeconds,
            @Nullable Integer seconds,
            @Nullable String detail) {}

    /**
     * @param state {@code collected}; {@code waiting}, when the session is settled and is looked at in a minute; or {@code
     *     none}, for one that hasn't been settled, never ran a minute, or whose evidence was deleted after 90 days
     */
    record SessionEvidenceView(
            @Schema(allowableValues = {"none", "waiting", "collected"})
            String state,

            List<EvidenceAttempt> attempts,
            @Nullable EvidenceTestJob testJob) {}

    private final SessionEvidence evidence;
    private final SessionOutcomes outcomes;
    private final JdbcClient jdbc;

    AdminEvidenceController(SessionEvidence evidence, SessionOutcomes outcomes, JdbcClient jdbc) {
        this.evidence = evidence;
        this.outcomes = outcomes;
        this.jdbc = jdbc;
    }

    @RequiresPermission(value = AdminPermission.SESSIONS_READ, record = "session")
    @GetMapping("/admin/v1/sessions/{id}/evidence")
    SessionEvidenceView evidence(@PathVariable UUID id) {
        if (outcomes.of(id).isEmpty()) {
            throw ApiProblem.of(Problem.NOT_FOUND, "There's no such session.");
        }
        var attempts = evidence.of(id).stream()
                .map(one -> new EvidenceAttempt(
                        one.attempt(),
                        one.hostId(),
                        EvidenceReceived.of(one.logs()),
                        EvidenceReceived.of(one.checkpoints()),
                        EvidenceReceived.of(one.outputs()),
                        one.reportedMinutes(),
                        one.chargedMinutes(),
                        one.idleMinutes(),
                        one.avgUtilPct()))
                .toList();
        var test = jdbc.sql("""
                        select state, before_opening, limit_seconds, seconds, detail from trust.test_jobs
                        where session_id = :session
                        """)
                .param("session", id)
                .query((rs, n) -> new EvidenceTestJob(
                        rs.getString("state"),
                        rs.getBoolean("before_opening"),
                        rs.getInt("limit_seconds"),
                        rs.getObject("seconds", Integer.class),
                        rs.getString("detail")))
                .optional()
                .orElse(null);
        return new SessionEvidenceView(
                !attempts.isEmpty() ? "collected" : evidence.due(id) ? "waiting" : "none", attempts, test);
    }
}
