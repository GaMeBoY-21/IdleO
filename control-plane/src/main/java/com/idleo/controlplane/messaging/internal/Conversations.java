package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.ContactHandles;
import com.idleo.controlplane.messaging.MessageSent;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The threads between renters and hosts, and what's in them (ADR 0078). A thread is someone's only when they're one of
 * its two sides: every read and write here starts from {@link #find}, and another person's thread is not found.
 */
@Component
class Conversations {

    /** The longest message, in characters as people count them (code points, not UTF-16 units). */
    static final int LONGEST = 2000;

    static final int PAGE = 50;

    private static final UUID NONE = new UUID(0, 0);

    /**
     * The other side of a thread's unread count, the last message shown in the list, and whether either blocked.
     * Hidden messages and the rename lines don't count as unread.
     */
    private static final String UNREAD = """
            (select count(*) from (select 1 from messaging.messages u
                where u.thread_id = x.id and u.kind = 'text' and u.hidden_at is null and u.sender <> x.me
                  and u.id > coalesce((select r.last_read from messaging.read_positions r
                                       where r.thread_id = x.id and r.side = x.me), :none)
                limit 100) c)""";

    record Pair(UUID id, UUID renterId, UUID hostId, Instant openedAt, Instant activeAt) {

        UUID account(Party party) {
            return party == Party.RENTER ? renterId : hostId;
        }
    }

    /** A thread as one of its sides sees it. */
    record Mine(Pair thread, Party me) {

        UUID id() {
            return thread.id();
        }

        UUID other() {
            return thread.account(me.other());
        }
    }

    /**
     * One message.
     *
     * @param kind {@code text}; {@code renamed}: the line "now @body" when the sender changed their username; or
     *     {@code erased}: its sender's account was deleted, and its words with it
     */
    record Line(
            UUID id,
            Party sender,
            String kind,
            String body,
            @Nullable UUID sessionId,
            Instant createdAt,
            @Nullable Instant hiddenAt,
            long version) {}

    /** A session between them, for the chips: its id and the GPU it ran on, never the laptop's own name. */
    record SessionChip(UUID sessionId, @Nullable String gpu, Instant startedAt) {}

    record Overview(Mine mine, @Nullable Line last, int unread, boolean blockedByMe, boolean blockedByThem) {}

    record Overviews(List<Overview> threads, @Nullable String nextCursor) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final MessageLimits limits;
    private final MessageSeal seal;

    Conversations(
            JdbcClient jdbc,
            Clock clock,
            IdGenerator ids,
            ApplicationEventPublisher events,
            TransactionTemplate transactions,
            MessageLimits limits,
            MessageSeal seal) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.ids = ids;
        this.events = events;
        this.transactions = transactions;
        this.limits = limits;
        this.seal = seal;
    }

    /**
     * Opens the renter and host's thread, if it isn't open yet, and adds the session to it: the one way a thread
     * begins. Safe to run twice for one session.
     */
    void open(UUID sessionId, UUID renterId, UUID hostId, @Nullable String gpu, Instant startedAt) {
        transactions.executeWithoutResult(status -> {
            var now = clock.instant();
            jdbc.sql("""
                            insert into messaging.threads (id, renter_id, host_id, opened_at, active_at)
                            values (:id, :renter, :host, :now, :now)
                            on conflict (renter_id, host_id) do nothing""")
                    .param("id", ids.newId())
                    .param("renter", renterId)
                    .param("host", hostId)
                    .param("now", Timestamp.from(now))
                    .update();
            jdbc.sql("""
                            insert into messaging.thread_sessions (session_id, thread_id, gpu, started_at)
                            select :session, t.id, :gpu, :started from messaging.threads t
                            where t.renter_id = :renter and t.host_id = :host
                            on conflict (session_id) do nothing""")
                    .param("session", sessionId)
                    .param("gpu", gpu)
                    .param("started", Timestamp.from(startedAt))
                    .param("renter", renterId)
                    .param("host", hostId)
                    .update();
        });
    }

    /** The thread, if {@code user} is one of its sides. */
    Optional<Mine> find(UUID threadId, UUID user) {
        return jdbc.sql("select id, renter_id, host_id, opened_at, active_at from messaging.threads where id = :id")
                .param("id", threadId)
                .query(Conversations::pair)
                .optional()
                .flatMap(thread -> mine(thread, user));
    }

    /** The thread a session of {@code user}'s belongs to, for "Message the host" on the session's page. */
    Optional<Mine> forSession(UUID sessionId, UUID user) {
        return jdbc.sql("""
                        select t.id, t.renter_id, t.host_id, t.opened_at, t.active_at
                        from messaging.thread_sessions s join messaging.threads t on t.id = s.thread_id
                        where s.session_id = :session""")
                .param("session", sessionId)
                .query(Conversations::pair)
                .optional()
                .flatMap(thread -> mine(thread, user));
    }

    /** Any thread, for an admin who came to it through a report. */
    Optional<Pair> thread(UUID threadId) {
        return jdbc.sql("select id, renter_id, host_id, opened_at, active_at from messaging.threads where id = :id")
                .param("id", threadId)
                .query(Conversations::pair)
                .optional();
    }

    private static Optional<Mine> mine(Pair thread, UUID user) {
        if (thread.renterId().equals(user)) {
            return Optional.of(new Mine(thread, Party.RENTER));
        }
        if (thread.hostId().equals(user)) {
            return Optional.of(new Mine(thread, Party.HOST));
        }
        return Optional.empty();
    }

    /** {@code user}'s threads, the most recently active first, a page at a time. */
    Overviews list(UUID user, @Nullable String cursor, int limit) {
        var after = Cursor.read(cursor);
        var rows = jdbc.sql("""
                        with x as (
                            (select t.*, 'renter' as me from messaging.threads t
                             where t.renter_id = :user and (t.active_at, t.id) < (:at, :id)
                             order by t.active_at desc, t.id desc limit :n)
                            union all
                            (select t.*, 'host' as me from messaging.threads t
                             where t.host_id = :user and (t.active_at, t.id) < (:at, :id)
                             order by t.active_at desc, t.id desc limit :n))
                        select x.id, x.renter_id, x.host_id, x.opened_at, x.active_at, x.me,
                               l.id as last_id, l.sender as last_sender, l.kind as last_kind, l.body as last_body,
                               l.body_sealed as last_body_sealed,
                               l.session_id as last_session, l.created_at as last_at, l.version as last_version,
                               %s as unread,
                               exists (select 1 from messaging.blocks b where b.thread_id = x.id and b.side = x.me)
                                   as blocked_by_me,
                               exists (select 1 from messaging.blocks b where b.thread_id = x.id and b.side <> x.me)
                                   as blocked_by_them
                        from x left join lateral (
                            select m.id, m.sender, m.kind, m.body, m.body_sealed, m.session_id, m.created_at, m.version
                            from messaging.messages m where m.thread_id = x.id and m.hidden_at is null
                            order by m.id desc limit 1) l on true
                        order by x.active_at desc, x.id desc limit :n""".formatted(UNREAD))
                .param("user", user)
                .param("at", Timestamp.from(after.at()))
                .param("id", after.id())
                .param("n", limit + 1)
                .param("none", NONE)
                .query((rs, n) -> new Overview(
                        new Mine(pair(rs, n), Party.of(rs.getString("me"))),
                        rs.getObject("last_id") == null
                                ? null
                                : new Line(
                                        rs.getObject("last_id", UUID.class),
                                        Party.of(rs.getString("last_sender")),
                                        rs.getString("last_kind"),
                                        seal.open(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("last_id", UUID.class),
                                                rs.getBytes("last_body_sealed"),
                                                rs.getString("last_body")),
                                        rs.getObject("last_session", UUID.class),
                                        rs.getTimestamp("last_at").toInstant(),
                                        null,
                                        rs.getLong("last_version")),
                        rs.getInt("unread"),
                        rs.getBoolean("blocked_by_me"),
                        rs.getBoolean("blocked_by_them")))
                .list();
        if (rows.size() <= limit) {
            return new Overviews(rows, null);
        }
        var shown = rows.subList(0, limit);
        var last = shown.getLast().mine().thread();
        return new Overviews(List.copyOf(shown), Cursor.write(last.activeAt(), last.id()));
    }

    /** One thread's summary, as {@link #list} gives it. */
    Overview overview(Mine mine) {
        var blocks = blocks(mine.id());
        var last = messages(mine.id(), null, 1, false);
        return new Overview(
                mine,
                last.isEmpty() ? null : last.getFirst(),
                unread(mine),
                blocks.contains(mine.me()),
                blocks.contains(mine.me().other()));
    }

    /**
     * A page of the thread's messages, newest first, older than {@code before} when it's given. A person never sees a
     * hidden one; an admin reading a reported thread does ({@code withHidden}).
     */
    List<Line> messages(UUID threadId, @Nullable UUID before, int limit, boolean withHidden) {
        return jdbc.sql("""
                        select id, thread_id, sender, kind, body, body_sealed, session_id, created_at, hidden_at, version
                        from messaging.messages
                        where thread_id = :thread and id < :before and (:hidden or hidden_at is null)
                        order by id desc limit :n""")
                .param("thread", threadId)
                .param("before", before == null ? new UUID(-1, -1) : before)
                .param("hidden", withHidden)
                .param("n", limit)
                .query(this::line)
                .list();
    }

    /** One of the thread's messages that its people can see: not hidden. */
    Optional<Line> message(UUID threadId, UUID messageId) {
        return jdbc.sql("""
                        select id, thread_id, sender, kind, body, body_sealed, session_id, created_at, hidden_at, version
                        from messaging.messages
                        where thread_id = :thread and id = :id and hidden_at is null""")
                .param("thread", threadId)
                .param("id", messageId)
                .query(this::line)
                .optional();
    }

    /** The sessions between them, newest first. */
    List<SessionChip> chips(UUID threadId) {
        return jdbc.sql("""
                        select session_id, gpu, started_at from messaging.thread_sessions
                        where thread_id = :thread order by started_at desc limit 20""")
                .param("thread", threadId)
                .query((rs, n) -> new SessionChip(
                        rs.getObject("session_id", UUID.class),
                        rs.getString("gpu"),
                        rs.getTimestamp("started_at").toInstant()))
                .list();
    }

    /** The GPU of each thread's newest session: the context beside the other side's username. */
    java.util.Map<UUID, String> newestGpus(java.util.Collection<UUID> threadIds) {
        if (threadIds.isEmpty()) {
            return java.util.Map.of();
        }
        var found = new java.util.HashMap<UUID, String>();
        jdbc.sql("""
                        select distinct on (thread_id) thread_id, gpu from messaging.thread_sessions
                        where thread_id in (:threads) order by thread_id, started_at desc""").param("threads", threadIds).query(rs -> {
            var gpu = rs.getString("gpu");
            if (gpu != null) {
                found.put(rs.getObject("thread_id", UUID.class), gpu);
            }
        });
        return found;
    }

    /** Which sides have blocked. */
    Set<Party> blocks(UUID threadId) {
        var found = EnumSet.noneOf(Party.class);
        jdbc.sql("select side from messaging.blocks where thread_id = :thread")
                .param("thread", threadId)
                .query(String.class)
                .list()
                .forEach(side -> found.add(Party.of(side)));
        return found;
    }

    /** How many of the other side's messages this side hasn't read, up to 100. */
    int unread(Mine mine) {
        return jdbc.sql("select " + UNREAD + " from (select :id as id, :me as me) x")
                .param("id", mine.id())
                .param("me", mine.me().value())
                .param("none", NONE)
                .query(Integer.class)
                .single();
    }

    /** Every thread's unread messages together, for the nav, up to 99. */
    int unreadTotal(UUID user) {
        var total = jdbc.sql("""
                        select coalesce(sum(%s), 0) from (
                            select t.id, case when t.renter_id = :user then 'renter' else 'host' end as me
                            from messaging.threads t where t.renter_id = :user or t.host_id = :user) x""".formatted(UNREAD))
                .param("user", user)
                .param("none", NONE)
                .query(Long.class)
                .single();
        return (int) Math.min(total, 99);
    }

    /**
     * Sends a message: refused while either side blocks, while the sender is restricted, over the limits, or when it
     * looks like contact details, which stay on IdleO. The message and its {@link MessageSent} commit together.
     */
    Line send(Mine mine, UUID sender, String typed, @Nullable UUID sessionId) {
        var body = typed.strip();
        if (body.isEmpty()) {
            throw ApiProblem.invalid("body", "Write something to send.");
        }
        if (body.codePointCount(0, body.length()) > LONGEST) {
            throw ApiProblem.invalid("body", "A message is at most " + LONGEST + " characters.");
        }
        if (!blocks(mine.id()).isEmpty()) {
            throw ApiProblem.of(
                    Problem.MESSAGES_BLOCKED,
                    blocks(mine.id()).contains(mine.me())
                            ? "You blocked them. Unblock them to send a message."
                            : "They can't be sent messages here any more.");
        }
        restrictedUntil(sender).ifPresent(until -> {
            throw ApiProblem.of(
                    Problem.MESSAGES_RESTRICTED,
                    "Your messages are restricted for now. You can still read them.",
                    "until",
                    until.toString());
        });
        ContactHandles.find(body).ifPresent(kind -> {
            throw ApiProblem.of(
                    Problem.MESSAGE_HOLDS_CONTACT_DETAILS,
                    "Contact details and payments stay on IdleO. Take out the "
                            + switch (kind) {
                                case PHONE -> "phone number";
                                case EMAIL -> "email address";
                                case UPI -> "UPI ID";
                                case PAYMENT -> "payment details";
                                case MESSAGING_APP -> "other messaging app";
                            }
                            + " and send it again.",
                    "kind",
                    kind.name().toLowerCase(java.util.Locale.ROOT));
        });
        if (sessionId != null
                && chips(mine.id()).stream().noneMatch(chip -> chip.sessionId().equals(sessionId))) {
            throw ApiProblem.invalid("sessionId", "That session isn't one between you.");
        }
        return transactions.execute(status -> {
            // One sender's sends one at a time, so two at once can't both slip under a limit.
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                    .param("key", "messages:" + sender)
                    .query()
                    .listOfRows();
            // To the microsecond, as PostgreSQL keeps it: a repeat's answer, rebuilt from the row, is the same.
            var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            limits.check(sender, mine.id(), now);
            var id = ids.newId();
            jdbc.sql("""
                            insert into messaging.messages
                                (id, thread_id, sender, sender_id, body_sealed, session_id, created_at)
                            values (:id, :thread, :sender, :sender_id, :sealed, :session, :now)""")
                    .param("id", id)
                    .param("thread", mine.id())
                    .param("sender", mine.me().value())
                    .param("sender_id", sender)
                    // Checked for contact details above, then sealed: the words are never in the database plain.
                    .param("sealed", seal.seal(mine.id(), id, body))
                    .param("session", sessionId)
                    .param("now", Timestamp.from(now))
                    .update();
            jdbc.sql("update messaging.threads set active_at = :now where id = :thread")
                    .param("now", Timestamp.from(now))
                    .param("thread", mine.id())
                    .update();
            // What you sent, you've read.
            read(mine, id, now);
            events.publishEvent(new MessageSent(id, mine.id(), sender, mine.other(), sessionId, now));
            return new Line(id, mine.me(), "text", body, sessionId, now, null, 0);
        });
    }

    /** Marks the thread read up to {@code upTo}, one of its messages; a position never moves back. */
    void markRead(Mine mine, UUID upTo) {
        var inThread = jdbc.sql(
                        "select exists (select 1 from messaging.messages where id = :id and thread_id = :thread)")
                .param("id", upTo)
                .param("thread", mine.id())
                .query(Boolean.class)
                .single();
        if (!inThread) {
            throw ApiProblem.invalid("upTo", "That message isn't in this conversation.");
        }
        read(mine, upTo, clock.instant());
    }

    private void read(Mine mine, UUID upTo, Instant now) {
        jdbc.sql("""
                        insert into messaging.read_positions (thread_id, side, last_read, read_at)
                        values (:thread, :side, :id, :now)
                        on conflict (thread_id, side) do update
                        set last_read = greatest(messaging.read_positions.last_read, excluded.last_read),
                            read_at = excluded.read_at""")
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .param("id", upTo)
                .param("now", Timestamp.from(now))
                .update();
    }

    void block(Mine mine) {
        jdbc.sql("""
                        insert into messaging.blocks (thread_id, side, blocked_at) values (:thread, :side, :now)
                        on conflict do nothing""")
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    void unblock(Mine mine) {
        jdbc.sql("delete from messaging.blocks where thread_id = :thread and side = :side")
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .update();
    }

    /** Until when Trust &amp; Safety has stopped {@code user} sending, if it has. */
    Optional<Instant> restrictedUntil(UUID user) {
        return jdbc.sql("select until from messaging.restrictions where user_id = :user and until > :now")
                .param("user", user)
                .param("now", Timestamp.from(clock.instant()))
                .query(Timestamp.class)
                .optional()
                .map(Timestamp::toInstant);
    }

    /** A restriction in force: when it ends, and its version, for the console's {@code If-Match} when it's lifted. */
    record Restriction(Instant until, long version) {}

    /** {@code user}'s restriction, if one is in force. */
    Optional<Restriction> restriction(UUID user) {
        return jdbc.sql("select until, version from messaging.restrictions where user_id = :user and until > :now")
                .param("user", user)
                .param("now", Timestamp.from(clock.instant()))
                .query((rs, row) -> new Restriction(rs.getTimestamp("until").toInstant(), rs.getLong("version")))
                .optional();
    }

    /** Stops {@code user} sending until {@code until}, for Trust &amp; Safety; a later restriction replaces it. */
    void restrict(UUID user, Instant until, String reason, UUID admin) {
        jdbc.sql("""
                        insert into messaging.restrictions (user_id, until, reason, restricted_by, restricted_at)
                        values (:user, :until, :reason, :admin, :now)
                        on conflict (user_id) do update
                        set until = excluded.until, reason = excluded.reason, restricted_by = excluded.restricted_by,
                            restricted_at = excluded.restricted_at""")
                .param("user", user)
                .param("until", Timestamp.from(until))
                .param("reason", reason)
                .param("admin", admin)
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    /** Lets {@code user} send again. */
    boolean lift(UUID user) {
        return jdbc.sql("delete from messaging.restrictions where user_id = :user")
                        .param("user", user)
                        .update()
                > 0;
    }

    /**
     * Puts "now @name" in each of the account's threads, once, from its side: the other side learns of the rename where
     * they talk. A rename isn't activity, so the threads keep their order.
     */
    void renamed(UUID account, String name) {
        var now = clock.instant();
        var threads = jdbc.sql("""
                        select id, case when renter_id = :account then 'renter' else 'host' end as side
                        from messaging.threads where renter_id = :account or host_id = :account""")
                .param("account", account)
                .query((rs, n) -> new Object[] {rs.getObject("id", UUID.class), rs.getString("side")})
                .list();
        for (var thread : threads) {
            var id = ids.newId();
            jdbc.sql("""
                            insert into messaging.messages (id, thread_id, sender, sender_id, kind, body_sealed, created_at)
                            select :id, :thread, :side, :account, 'renamed', :sealed, :now
                            where not exists (select 1 from messaging.messages
                                              where thread_id = :thread and kind = 'renamed' and sender_id = :account
                                                and created_at >= :since)""")
                    .param("id", id)
                    .param("thread", thread[0])
                    .param("side", thread[1])
                    .param("account", account)
                    .param("sealed", seal.seal((UUID) thread[0], id, name))
                    .param("now", Timestamp.from(now))
                    // The same event delivered again adds nothing: a username changes at most once a month, so a rename
                    // line from this account within the hour is this one.
                    .param("since", Timestamp.from(now.minusSeconds(3600)))
                    .update();
            changedQuietly((UUID) thread[0]);
        }
    }

    /**
     * Hides one message of the thread from both sides, for Trust &amp; Safety: kept for the report and its appeal.
     *
     * @return false when it isn't in the thread
     */
    boolean hide(UUID threadId, UUID messageId, UUID admin, String reason) {
        var hidden = jdbc.sql("""
                        update messaging.messages set hidden_at = :now, hidden_by = :admin, hidden_reason = :reason
                        where id = :id and thread_id = :thread and hidden_at is null""")
                .param("now", Timestamp.from(clock.instant()))
                .param("admin", admin)
                .param("reason", reason)
                .param("id", messageId)
                .param("thread", threadId)
                .update();
        if (hidden > 0) {
            changedQuietly(threadId);
        }
        return hidden > 0
                || jdbc.sql("select exists (select 1 from messaging.messages where id = :id and thread_id = :thread)")
                        .param("id", messageId)
                        .param("thread", threadId)
                        .query(Boolean.class)
                        .single();
    }

    /** A change the open screens should see that isn't activity: the thread keeps its place in the lists. */
    private void changedQuietly(UUID threadId) {
        jdbc.sql("update messaging.threads set version = version + 1 where id = :thread")
                .param("thread", threadId)
                .update();
    }

    private static Pair pair(ResultSet rs, int n) throws SQLException {
        return new Pair(
                rs.getObject("id", UUID.class),
                rs.getObject("renter_id", UUID.class),
                rs.getObject("host_id", UUID.class),
                rs.getTimestamp("opened_at").toInstant(),
                rs.getTimestamp("active_at").toInstant());
    }

    Line line(ResultSet rs, int n) throws SQLException {
        var hidden = rs.getTimestamp("hidden_at");
        var id = rs.getObject("id", UUID.class);
        return new Line(
                id,
                Party.of(rs.getString("sender")),
                rs.getString("kind"),
                seal.open(rs.getObject("thread_id", UUID.class), id, rs.getBytes("body_sealed"), rs.getString("body")),
                rs.getObject("session_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                hidden == null ? null : hidden.toInstant(),
                rs.getLong("version"));
    }

    /** Where a page of threads starts: after this activity time and id. */
    record Cursor(Instant at, UUID id) {

        static Cursor read(@Nullable String cursor) {
            if (cursor == null || cursor.isBlank()) {
                return new Cursor(Instant.parse("9999-12-31T00:00:00Z"), new UUID(-1, -1));
            }
            try {
                var parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", 2);
                return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
            } catch (RuntimeException notOurs) {
                throw ApiProblem.invalid("cursor", "That cursor isn't one this list gave.");
            }
        }

        static String write(Instant at, UUID id) {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString((at + "|" + id).getBytes(StandardCharsets.UTF_8));
        }
    }
}
