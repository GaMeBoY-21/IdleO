package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.identity.Usernames;
import com.idleo.controlplane.messaging.MessagesWaiting;
import jakarta.validation.constraints.NotNull;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.annotation.Validated;

/**
 * The email about unread messages (ADR 0078): once someone's messages have waited unread for a while, the notifications
 * module is told ({@link MessagesWaiting}, through the outbox), and emails them if they want it. At most once an hour for
 * each thread, and only for messages that came after the last email. None about a conversation the person muted.
 */
@Component
@EnableConfigurationProperties(MessageDigests.Properties.class)
class MessageDigests {

    static final Duration AT_MOST_EVERY = Duration.ofHours(1);

    /**
     * @param every how often to look
     * @param unreadFor how long a message waits unread before it's emailed: someone reading in the app isn't emailed
     */
    @ConfigurationProperties("messaging.digests")
    @Validated
    record Properties(@NotNull Duration every, @NotNull Duration unreadFor) {}

    private record Due(UUID threadId, String side, UUID recipient, UUID sender, int unread, UUID first) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Usernames usernames;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final OneAtATime oneAtATime;
    private final Properties properties;

    MessageDigests(
            JdbcClient jdbc,
            Clock clock,
            Usernames usernames,
            ApplicationEventPublisher events,
            TransactionTemplate transactions,
            OneAtATime oneAtATime,
            Properties properties) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.usernames = usernames;
        this.events = events;
        this.transactions = transactions;
        this.oneAtATime = oneAtATime;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${messaging.digests.every}", initialDelayString = "${messaging.digests.every}")
    void scheduled() {
        oneAtATime.run("messaging:digests", this::send);
    }

    /** Tells the notifications module about each thread whose unread messages are due an email; how many. */
    int send() {
        var now = clock.instant();
        var due = jdbc.sql("""
                        with x as (
                            select t.id as thread_id, s.side,
                                   case when s.side = 'renter' then t.renter_id else t.host_id end as recipient,
                                   case when s.side = 'renter' then t.host_id else t.renter_id end as sender
                            from messaging.threads t cross join (values ('renter'), ('host')) s (side)
                            where t.active_at > :recent)
                        select x.thread_id, x.side, x.recipient, x.sender, u.n, u.first
                        from x
                        left join messaging.digests d on d.thread_id = x.thread_id and d.side = x.side
                        left join messaging.thread_settings k on k.thread_id = x.thread_id and k.side = x.side
                        cross join lateral (
                            select count(*) as n, (array_agg(m.id order by m.id))[1] as first,
                                   min(m.created_at) as oldest, max(m.created_at) as newest
                            from messaging.messages m
                            where m.thread_id = x.thread_id and m.sender <> x.side and m.kind = 'text'
                              and m.hidden_at is null
                              and not exists (select 1 from messaging.removals g
                                              where g.message_id = m.id and g.side = x.side)
                              and m.id > coalesce((select r.last_read from messaging.read_positions r
                                                   where r.thread_id = x.thread_id and r.side = x.side), :none)) u
                        where u.n > 0 and u.oldest < :quiet and coalesce(k.muted_until, '-infinity') <= :now
                          and u.newest > coalesce(d.sent_at, '-infinity'::timestamptz)
                          and coalesce(d.sent_at, '-infinity'::timestamptz) < :hour_ago""")
                .param("recent", Timestamp.from(now.minus(Duration.ofDays(2))))
                .param("now", Timestamp.from(now))
                .param("none", new UUID(0, 0))
                .param("quiet", Timestamp.from(now.minus(properties.unreadFor())))
                .param("hour_ago", Timestamp.from(now.minus(AT_MOST_EVERY)))
                .query((rs, n) -> new Due(
                        rs.getObject("thread_id", UUID.class),
                        rs.getString("side"),
                        rs.getObject("recipient", UUID.class),
                        rs.getObject("sender", UUID.class),
                        rs.getInt("n"),
                        rs.getObject("first", UUID.class)))
                .list();
        if (due.isEmpty()) {
            return 0;
        }
        var shown = usernames.shown(due.stream().map(Due::sender).toList());
        for (var one : due) {
            transactions.executeWithoutResult(status -> {
                jdbc.sql("""
                                insert into messaging.digests (thread_id, side, sent_at) values (:thread, :side, :now)
                                on conflict (thread_id, side) do update set sent_at = excluded.sent_at""")
                        .param("thread", one.threadId())
                        .param("side", one.side())
                        .param("now", Timestamp.from(now))
                        .update();
                var from = shown.get(one.sender());
                events.publishEvent(new MessagesWaiting(
                        one.recipient(),
                        one.threadId(),
                        from == null || from.deleted() ? null : from.username(),
                        one.unread(),
                        one.first(),
                        one.side().equals("host")));
            });
        }
        return due.size();
    }
}
