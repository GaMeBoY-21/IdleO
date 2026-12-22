package com.idleo.controlplane.messaging.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Where each side has read, received and seen to (ADR 0082), and so what ticks the other side is shown. A tick never
 * lies: a position names the newest message of the other side that an app was actually given, only moves forward, and
 * is not written while either side blocks; "seen" is written only while the reader has seen ticks on, and shown only
 * while both do.
 */
@Component
class Receipts {

    static final UUID NONE = new UUID(0, 0);

    /**
     * A new message for this person that no app of theirs has received yet: what to acknowledge.
     *
     * @param from the sender's account
     */
    record Arrival(UUID threadId, UUID upTo, UUID from, boolean muted) {}

    /** Seen: everything after {@code after} up to {@code upTo}, at {@code at}, when that's known. */
    record Mark(UUID after, UUID upTo, @Nullable Instant at) {}

    /** The other side's positions in one thread, as this side may be told them. */
    record Theirs(@Nullable UUID delivered, List<Mark> seen) {

        /** {@code sent}, {@code delivered} or {@code seen}, for one of this side's own messages. */
        String state(UUID message) {
            if (seenMark(message).isPresent()
                    || seen.stream().anyMatch(mark -> mark.upTo().compareTo(message) >= 0)) {
                return "seen";
            }
            return delivered != null && delivered.compareTo(message) >= 0 ? "delivered" : "sent";
        }

        @Nullable
        Instant seenAt(UUID message) {
            return seenMark(message).map(Mark::at).orElse(null);
        }

        private Optional<Mark> seenMark(UUID message) {
            return seen.stream()
                    .filter(mark ->
                            mark.after().compareTo(message) < 0 && mark.upTo().compareTo(message) >= 0)
                    .findFirst();
        }
    }

    private final JdbcClient jdbc;
    private final Preferences preferences;

    Receipts(JdbcClient jdbc, Preferences preferences) {
        this.jdbc = jdbc;
        this.preferences = preferences;
    }

    /**
     * Records that this side has read up to {@code upTo}, one of the thread's messages: its unread count, and, when
     * {@code upTo} is one of the other side's and neither blocks, that it was delivered and (with seen ticks on) seen.
     * Called inside a transaction.
     *
     * @return whether the other side's ticks changed
     */
    boolean read(Conversations.Mine mine, UUID upTo, boolean blocked, Instant now) {
        var before = jdbc.sql("""
                        select last_read from messaging.read_positions
                        where thread_id = :thread and side = :side for update""")
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .query(UUID.class)
                .optional()
                .orElse(NONE);
        jdbc.sql("""
                        insert into messaging.read_positions (thread_id, side, last_read, read_at)
                        values (:thread, :side, :id, :now)
                        on conflict (thread_id, side) do update
                        set last_read = excluded.last_read, read_at = excluded.read_at
                        where messaging.read_positions.last_read < excluded.last_read""")
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .param("id", upTo)
                .param("now", Timestamp.from(now))
                .update();
        jdbc.sql("""
                        update messaging.thread_settings set marked_unread_at = null, updated_at = :now
                        where thread_id = :thread and side = :side and marked_unread_at is not null""")
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .param("now", Timestamp.from(now))
                .update();
        if (blocked || !isTheirs(mine, upTo)) {
            return false;
        }
        var changed = advanceDelivered(mine, upTo, now);
        if (!preferences.of(mine.account()).seenTicks()) {
            return changed;
        }
        var marked = jdbc.sql("""
                        select up_to_id from messaging.seen_marks
                        where thread_id = :thread and side = :side order by up_to_id desc limit 1""")
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .query(UUID.class)
                .optional()
                .orElse(NONE);
        // What was read before, with ticks off or before there were ticks, gets no time of its own.
        var after = marked.compareTo(before) >= 0 ? marked : before;
        if (upTo.compareTo(after) <= 0) {
            return changed;
        }
        return jdbc.sql("""
                        insert into messaging.seen_marks (thread_id, side, up_to_id, after_id, seen_at)
                        values (:thread, :side, :up_to, :after, :now) on conflict do nothing""")
                                .param("thread", mine.id())
                                .param("side", mine.me().value())
                                .param("up_to", upTo)
                                .param("after", after)
                                .param("now", Timestamp.from(now))
                                .update()
                        > 0
                || changed;
    }

    /**
     * Records that an app of this side was given the other side's messages up to {@code upTo}, which must be one of
     * theirs in this thread. Nothing is recorded while either side blocks.
     *
     * @return whether the position moved
     */
    boolean delivered(Conversations.Mine mine, UUID upTo, boolean blocked, Instant now) {
        return !blocked && advanceDelivered(mine, upTo, now);
    }

    /** Whether {@code message} is one the other side of this thread wrote. */
    boolean isTheirs(Conversations.Mine mine, UUID message) {
        return jdbc.sql("""
                        select exists (select 1 from messaging.messages
                                       where id = :id and thread_id = :thread and sender <> :side
                                         and kind <> 'renamed')""")
                .param("id", message)
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .query(Boolean.class)
                .single();
    }

    private boolean advanceDelivered(Conversations.Mine mine, UUID upTo, Instant now) {
        return jdbc.sql("""
                        insert into messaging.delivered_positions (thread_id, side, last_delivered, delivered_at)
                        values (:thread, :side, :id, :now)
                        on conflict (thread_id, side) do update
                        set last_delivered = excluded.last_delivered, delivered_at = excluded.delivered_at
                        where messaging.delivered_positions.last_delivered < excluded.last_delivered""")
                        .param("thread", mine.id())
                        .param("side", mine.me().value())
                        .param("id", upTo)
                        .param("now", Timestamp.from(now))
                        .update()
                > 0;
    }

    /** The other side's positions in this thread, as this side may see them, for messages from {@code oldest} on. */
    Theirs theirs(Conversations.Mine mine, UUID oldest) {
        var side = mine.me().other().value();
        var delivered = jdbc.sql("""
                        select last_delivered from messaging.delivered_positions
                        where thread_id = :thread and side = :side""")
                .param("thread", mine.id())
                .param("side", side)
                .query(UUID.class)
                .optional()
                .orElse(null);
        if (!preferences.seenBetween(mine.account(), mine.other())) {
            return new Theirs(delivered, List.of());
        }
        var seen = jdbc.sql("""
                        select after_id, up_to_id, seen_at from messaging.seen_marks
                        where thread_id = :thread and side = :side and up_to_id >= :oldest order by up_to_id""")
                .param("thread", mine.id())
                .param("side", side)
                .param("oldest", oldest)
                .query((rs, n) -> {
                    var at = rs.getTimestamp("seen_at");
                    return new Mark(
                            rs.getObject("after_id", UUID.class),
                            rs.getObject("up_to_id", UUID.class),
                            at == null ? null : at.toInstant());
                })
                .list();
        return new Theirs(delivered, seen);
    }

    /** What's waiting for an app of {@code user}'s to say it has it: the newest of the other side's in each thread. */
    List<Arrival> arrivals(UUID user, Instant now) {
        return jdbc.sql("""
                        select x.id, m.id as up_to,
                               case when x.me = 'renter' then x.host_id else x.renter_id end as sender,
                               coalesce(k.muted_until > :now, false) as muted
                        from (select t.*, case when t.renter_id = :user then 'renter' else 'host' end as me
                              from messaging.threads t where t.renter_id = :user or t.host_id = :user) x
                        cross join lateral (
                            select u.id from messaging.messages u
                            where u.thread_id = x.id and u.sender <> x.me and u.kind = 'text' and u.hidden_at is null
                            order by u.id desc limit 1) m
                        left join messaging.delivered_positions d on d.thread_id = x.id and d.side = x.me
                        left join messaging.thread_settings k on k.thread_id = x.id and k.side = x.me
                        where m.id > coalesce(d.last_delivered, :none)
                          and not exists (select 1 from messaging.blocks b where b.thread_id = x.id)
                        order by x.active_at desc limit 100""")
                .param("user", user)
                .param("none", NONE)
                .param("now", Timestamp.from(now))
                .query((rs, n) -> new Arrival(
                        rs.getObject("id", UUID.class),
                        rs.getObject("up_to", UUID.class),
                        rs.getObject("sender", UUID.class),
                        rs.getBoolean("muted")))
                .list();
    }
}
