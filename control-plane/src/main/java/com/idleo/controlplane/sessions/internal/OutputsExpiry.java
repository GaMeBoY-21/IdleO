package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.JobAges;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.RetentionPeriods;
import com.idleo.controlplane.sessions.OutputsExpiring;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Warns a renter before the outputs of a completed session are deleted ({@link SessionFilesRetention}): {@link
 * OutputsExpiring}, {@code sessions.outputs-warning.before} (3 days) ahead, for notifications to deliver (ADR 0026). Each
 * session is warned about once, and a renter's sessions due within a day of the first are one notice, not one each. The
 * sessions are marked in the transaction that publishes it.
 */
@Component
class OutputsExpiry {

    static final String TASK = "outputs-warning";
    private static final int BATCH = 200;
    /** Sessions due this soon after the first join its notice. */
    private static final Duration TOGETHER = Duration.ofDays(1);

    private static final Logger log = LoggerFactory.getLogger(OutputsExpiry.class);

    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    private final RetentionPeriods periods;
    private final Duration before;
    private final OneAtATime oneAtATime;
    private final JobAges ages;
    private final TransactionTemplate transactions;
    private final Clock clock;

    OutputsExpiry(
            JdbcClient jdbc,
            ApplicationEventPublisher events,
            RetentionPeriods periods,
            @Value("${sessions.outputs-warning.before}") Duration before,
            OneAtATime oneAtATime,
            JobAges ages,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.jdbc = jdbc;
        this.events = events;
        this.periods = periods;
        this.before = before;
        this.oneAtATime = oneAtATime;
        this.ages = ages;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        ages.register(TASK);
    }

    @Scheduled(
            fixedDelayString = "${sessions.outputs-warning.every}",
            initialDelayString = "${sessions.outputs-warning.every}")
    void warn() {
        try {
            oneAtATime.run(TASK, () -> {
                warnSome();
                ages.succeeded(TASK);
            });
        } catch (RuntimeException e) {
            log.warn("Warning renters about outputs to be deleted failed; it runs again at the next turn", e);
        }
    }

    private record Due(UUID id, UUID renterId, Instant endedAt) {}

    /** Publishes one event for each renter among the sessions now due a warning: how many. */
    int warnSome() {
        var kept = periods.of("outputs");
        var now = Instant.now(clock);
        var published = transactions.execute(status -> {
            // Those due now, and each such renter's others due within a day of now, so they're told of them together.
            var due = jdbc.sql("""
                            select id, renter_id, state_changed_at from sessions.sessions
                            where state = 'COMPLETED' and files_deleted_at is null and outputs_notice_at is null
                              and state_changed_at > :gone and state_changed_at <= :together
                              and renter_id in (
                                  select renter_id from sessions.sessions
                                  where state = 'COMPLETED' and files_deleted_at is null and outputs_notice_at is null
                                    and state_changed_at > :gone and state_changed_at <= :due
                                  order by state_changed_at limit :batch)
                            order by state_changed_at, id
                            for update skip locked
                            """)
                    .param("gone", Timestamp.from(now.minus(kept)))
                    .param("due", Timestamp.from(now.minus(kept).plus(before)))
                    .param(
                            "together",
                            Timestamp.from(now.minus(kept).plus(before).plus(TOGETHER)))
                    .param("batch", BATCH)
                    .query((rs, n) -> new Due(
                            rs.getObject("id", UUID.class),
                            rs.getObject("renter_id", UUID.class),
                            rs.getTimestamp("state_changed_at").toInstant()))
                    .list();
            var byRenter = new LinkedHashMap<UUID, List<Due>>();
            due.forEach(session -> byRenter.computeIfAbsent(session.renterId(), renter -> new ArrayList<>())
                    .add(session));
            byRenter.forEach((renter, sessions) -> {
                jdbc.sql("update sessions.sessions set outputs_notice_at = :now where id in (:ids)")
                        .param("now", Timestamp.from(now))
                        .param("ids", sessions.stream().map(Due::id).toList())
                        .update();
                var first = sessions.getFirst();
                events.publishEvent(new OutputsExpiring(
                        renter, first.id(), sessions.size(), first.endedAt().plus(kept), kept.toDays()));
            });
            return byRenter.size();
        });
        return published == null ? 0 : published;
    }
}
