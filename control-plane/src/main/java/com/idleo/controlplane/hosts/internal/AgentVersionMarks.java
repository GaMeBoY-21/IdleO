package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.SemanticVersion;
import com.idleo.controlplane.hosts.AgentVersionsChanged;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Marking a version of the Windows app as must update or blocked, and taking the mark off (ADR 0094), audited. */
@Service
class AgentVersionMarks {

    enum Mark {
        MUST_UPDATE,
        BLOCKED,
        NONE;

        String stored() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Mark of(String stored) {
            return Arrays.stream(values())
                    .filter(mark -> mark.stored().equals(stored))
                    .findFirst()
                    .orElseThrow(() -> ApiProblem.invalid("mark", "is must_update, blocked or none."));
        }
    }

    private final JdbcClient jdbc;
    private final AuditTrail audit;
    private final AgentVersionPolicy policy;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    AgentVersionMarks(
            JdbcClient jdbc,
            AuditTrail audit,
            AgentVersionPolicy policy,
            ApplicationEventPublisher events,
            Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.policy = policy;
        this.events = events;
        this.clock = clock;
    }

    /** The mark in words, for the Owners' notice of who asked. */
    static String words(String version, String mark) {
        return switch (Mark.of(mark)) {
            case BLOCKED -> "blocked version " + version + " of the app";
            case MUST_UPDATE -> "made laptops on version " + version + " update before their next job";
            case NONE -> "took the mark off version " + version + " of the app";
        };
    }

    /** What the version is marked now, {@code NONE} if it isn't. */
    Mark current(String version) {
        return jdbc.sql("select mark from hosts.agent_versions where release = :release")
                .param("release", version)
                .query(String.class)
                .optional()
                .map(Mark::of)
                .orElse(Mark.NONE);
    }

    static void requireVersion(String version) {
        if (SemanticVersion.parse(version).isEmpty()) {
            throw ApiProblem.invalid("id", "is a version, such as 0.2.0.");
        }
    }

    @Transactional
    public void mark(String version, Mark mark, @Nullable String hostMessage, String reason, AuditTrail.Actor actor) {
        requireVersion(version);
        var before = current(version);
        if (before == mark) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "Version " + version + " is marked that way already.");
        }
        var told = mark == Mark.NONE ? null : hostMessage;
        if (mark != Mark.NONE && (told == null || told.isBlank())) {
            throw ApiProblem.invalid("hostMessage", "says why, in plain words, for the version's hosts.");
        }
        jdbc.sql("""
                        insert into hosts.agent_versions (release, mark, host_message, reason, changed_by, changed_at)
                        values (:release, :mark, :told, :reason, :by, :now)
                        on conflict (release) do update set mark = excluded.mark,
                            host_message = excluded.host_message, reason = excluded.reason,
                            changed_by = excluded.changed_by, changed_at = excluded.changed_at
                        """)
                .param("release", version)
                .param("mark", mark.stored())
                .param("told", told)
                .param("reason", reason)
                .param("by", actor.userId())
                .param("now", Timestamp.from(clock.instant()))
                .update();
        audit.record(new AuditTrail.Entry(
                actor,
                "version.mark",
                "agent_version",
                version,
                reason,
                Map.of("mark", before.stored()),
                Map.of("mark", mark.stored())));
        // Seen at once here, once it's committed; every other instance reads it within a few seconds.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                policy.forget();
            }
        });
        events.publishEvent(new AgentVersionsChanged(version));
    }
}
