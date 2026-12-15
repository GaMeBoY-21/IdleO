package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.trust.RatingWanted;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The one email asking for a rating (ADR 0028's addendum): an hour after a finished session that ran 10 minutes or more,
 * if it's still unrated and its renter didn't say "Not now", the notifications module is told ({@link RatingWanted},
 * through the outbox) and emails them if they've left that kind on. A session gets one, a renter at most one a day,
 * and none while the {@code ratings} flag is paused. A session that ended more than a day ago is never reminded of, so
 * a renter with three sessions in a day hears once, not on three days.
 */
@Component
class RatingReminders {

    /** A session shorter than this isn't worth an email. */
    static final Duration WORTH_ASKING_FROM = Duration.ofMinutes(10);

    /** How long after the end it's asked: long enough to have looked at the outputs. */
    static final Duration AFTER = Duration.ofHours(1);

    /** No later than this after the end. */
    static final Duration UNTIL = Duration.ofDays(1);

    /** At most one email in this long for each renter. */
    static final Duration ONE_IN = Duration.ofDays(1);

    private record Due(UUID renterId, UUID sessionId) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Flags flags;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final OneAtATime oneAtATime;

    RatingReminders(
            JdbcClient jdbc,
            Clock clock,
            Flags flags,
            ApplicationEventPublisher events,
            PlatformTransactionManager transactionManager,
            OneAtATime oneAtATime) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.flags = flags;
        this.events = events;
        this.transactions = new TransactionTemplate(transactionManager);
        this.oneAtATime = oneAtATime;
    }

    @Scheduled(
            fixedDelayString = "${trust.ratings.reminders-every}",
            initialDelayString = "${trust.ratings.reminders-every}")
    void scheduled() {
        oneAtATime.run("trust:rating-reminders", this::send);
    }

    /** Tells the notifications module about each renter's session that's due its reminder now; how many. */
    int send() {
        if (flags.paused(Flag.RATINGS)) {
            return 0;
        }
        var now = clock.instant();
        var due = jdbc.sql("""
                        select distinct on (s.renter_id) s.renter_id, s.session_id
                        from trust.ended_sessions s
                        where s.state = 'COMPLETED'
                          and s.started_at is not null and s.ended_at >= s.started_at + make_interval(mins => :worth)
                          and s.ended_at <= :hourAgo and s.ended_at > :dayAgo
                          and not exists (select 1 from trust.ratings r where r.session_id = s.session_id)
                          and not exists (select 1 from trust.rating_dismissals d where d.session_id = s.session_id)
                          and not exists (select 1 from trust.rating_reminders m where m.session_id = s.session_id)
                          and not exists (select 1 from trust.rating_reminders m
                                          where m.renter_id = s.renter_id and m.sent_at > :oneIn)
                        order by s.renter_id, s.ended_at desc
                        """)
                .param("worth", (int) WORTH_ASKING_FROM.toMinutes())
                .param("hourAgo", Timestamp.from(now.minus(AFTER)))
                .param("dayAgo", Timestamp.from(now.minus(UNTIL)))
                .param("oneIn", Timestamp.from(now.minus(ONE_IN)))
                .query((rs, n) ->
                        new Due(rs.getObject("renter_id", UUID.class), rs.getObject("session_id", UUID.class)))
                .list();
        for (var one : due) {
            transactions.executeWithoutResult(status -> {
                var kept = jdbc.sql("""
                                insert into trust.rating_reminders (session_id, renter_id, sent_at)
                                values (:sessionId, :renterId, :now)
                                on conflict (session_id) do nothing
                                """)
                        .param("sessionId", one.sessionId())
                        .param("renterId", one.renterId())
                        .param("now", Timestamp.from(now))
                        .update();
                if (kept == 1) {
                    events.publishEvent(new RatingWanted(one.renterId(), one.sessionId()));
                }
            });
        }
        return due.size();
    }
}
