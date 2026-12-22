package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.messaging.MessageSent;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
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

    static final int PAGE = 50;

    private static final UUID NONE = new UUID(0, 0);

    /**
     * How many of the other side's messages this side hasn't read, up to 100. Hidden, deleted and rename lines don't
     * count.
     */
    private static final String UNREAD = """
            (select count(*) from (select 1 from messaging.messages u
                where u.thread_id = x.id and u.kind = 'text' and u.hidden_at is null and u.sender <> x.me
                  and u.id > coalesce((select r.last_read from messaging.read_positions r
                                       where r.thread_id = x.id and r.side = x.me), :none)
                  and not exists (select 1 from messaging.removals g where g.message_id = u.id and g.side = x.me)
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

        UUID account() {
            return thread.account(me);
        }

        UUID other() {
            return thread.account(me.other());
        }
    }

    /**
     * One message.
     *
     * @param kind {@code text}; {@code renamed}: the line "now @body" when the sender changed their username; or
     *     {@code erased}: no words, because its sender's account was deleted or ({@code deletedAt}) they deleted it
     * @param replyTo the message it quotes, by id alone
     */
    record Line(
            UUID id,
            Party sender,
            String kind,
            String body,
            @Nullable UUID sessionId,
            @Nullable UUID replyTo,
            Instant createdAt,
            @Nullable Instant editedAt,
            @Nullable Instant deletedAt,
            @Nullable Instant hiddenAt,
            long version) {}

    /** A session between them, for the chips: its id and the GPU it ran on, never the laptop's own name. */
    record SessionChip(UUID sessionId, @Nullable String gpu, Instant startedAt) {}

    /** How this side keeps the conversation; never shown to the other. */
    record Kept(boolean pinned, @Nullable Instant mutedUntil, boolean archived, boolean markedUnread) {

        static final Kept AS_IT_CAME = new Kept(false, null, false, false);
    }

    /**
     * @param lastState {@code sent}, {@code delivered} or {@code seen}, when the last message is this side's
     * @param readUpTo how far this side has read
     */
    record Overview(
            Mine mine,
            @Nullable Line last,
            @Nullable String lastState,
            @Nullable Instant lastSeenAt,
            int unread,
            @Nullable UUID readUpTo,
            boolean blockedByMe,
            boolean blockedByThem,
            Kept kept) {}

    record Overviews(List<Overview> threads, @Nullable String nextCursor) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final MessageLimits limits;
    private final MessageSeal seal;
    private final MessageWords words;
    private final Receipts receipts;

    Conversations(
            JdbcClient jdbc,
            Clock clock,
            IdGenerator ids,
            ApplicationEventPublisher events,
            TransactionTemplate transactions,
            MessageLimits limits,
            MessageSeal seal,
            MessageWords words,
            Receipts receipts) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.ids = ids;
        this.events = events;
        this.transactions = transactions;
        this.limits = limits;
        this.seal = seal;
        this.words = words;
        this.receipts = receipts;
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

    /**
     * {@code user}'s threads, the most recently active first, a page at a time: the archived ones, or the rest with the
     * pinned ones ahead on the first page.
     */
    Overviews list(UUID user, @Nullable String cursor, int limit, boolean archived) {
        var after = Cursor.read(cursor);
        var filter = archived ? "k.archived_at is not null" : "k.archived_at is null and k.pinned_at is null";
        var rows = overviews(user, filter, after, limit + 1);
        var shown = rows.size() <= limit ? rows : rows.subList(0, limit);
        var next = rows.size() <= limit
                ? null
                : Cursor.write(
                        shown.getLast().mine().thread().activeAt(),
                        shown.getLast().mine().id());
        if (archived || (cursor != null && !cursor.isBlank())) {
            return new Overviews(List.copyOf(shown), next);
        }
        var all = new ArrayList<>(
                overviews(user, "k.archived_at is null and k.pinned_at is not null", Cursor.read(null), 10));
        all.addAll(shown);
        return new Overviews(all, next);
    }

    /** One thread's summary, as {@link #list} gives it. */
    Overview overview(Mine mine) {
        return overviews(mine.account(), "t.id = '" + mine.id() + "'::uuid", Cursor.read(null), 1)
                .getFirst();
    }

    /** @param filter which of the person's threads, over {@code t} (the thread) and {@code k} (their settings) */
    private List<Overview> overviews(UUID user, String filter, Cursor after, int limit) {
        var side = """
                (select t.*, '%1$s' as me, k.pinned_at, k.muted_until, k.archived_at, k.marked_unread_at
                 from messaging.threads t
                 left join messaging.thread_settings k on k.thread_id = t.id and k.side = '%1$s'
                 where t.%1$s_id = :user and (t.active_at, t.id) < (:at, :id) and %2$s
                 order by t.active_at desc, t.id desc limit :n)""";
        return jdbc.sql("""
                        with x as (%s
                            union all
                            %s)
                        select x.id, x.renter_id, x.host_id, x.opened_at, x.active_at, x.me,
                               x.pinned_at, x.muted_until, x.archived_at, x.marked_unread_at,
                               l.id as last_id, l.sender as last_sender, l.kind as last_kind, l.body as last_body,
                               l.body_sealed as last_body_sealed, l.session_id as last_session,
                               l.created_at as last_at, l.edited_at as last_edited, l.deleted_at as last_deleted,
                               l.version as last_version,
                               r.last_read, od.last_delivered as their_delivered, os.up_to_id as their_seen,
                               sm.seen_at as last_seen_at,
                               coalesce(mp.seen_ticks, true) and coalesce(op.seen_ticks, true) as seen_shown,
                               %s as unread,
                               exists (select 1 from messaging.blocks b where b.thread_id = x.id and b.side = x.me)
                                   as blocked_by_me,
                               exists (select 1 from messaging.blocks b where b.thread_id = x.id and b.side <> x.me)
                                   as blocked_by_them
                        from x
                        left join lateral (
                            select m.id, m.sender, m.kind, m.body, m.body_sealed, m.session_id, m.created_at,
                                   m.edited_at, m.deleted_at, m.version
                            from messaging.messages m
                            where m.thread_id = x.id and m.hidden_at is null
                              and not exists (select 1 from messaging.removals g
                                              where g.message_id = m.id and g.side = x.me)
                            order by m.id desc limit 1) l on true
                        left join messaging.read_positions r on r.thread_id = x.id and r.side = x.me
                        left join messaging.delivered_positions od on od.thread_id = x.id and od.side <> x.me
                        left join lateral (
                            select s.up_to_id from messaging.seen_marks s
                            where s.thread_id = x.id and s.side <> x.me order by s.up_to_id desc limit 1) os on true
                        left join lateral (
                            select s.seen_at from messaging.seen_marks s
                            where s.thread_id = x.id and s.side <> x.me and s.up_to_id >= l.id and s.after_id < l.id
                            limit 1) sm on true
                        left join messaging.preferences mp on mp.user_id = :user
                        left join messaging.preferences op
                            on op.user_id = case when x.me = 'renter' then x.host_id else x.renter_id end
                        order by x.active_at desc, x.id desc limit :n""".formatted(side.formatted("renter", filter), side.formatted("host", filter), UNREAD))
                .param("user", user)
                .param("at", Timestamp.from(after.at()))
                .param("id", after.id())
                .param("n", limit)
                .param("none", NONE)
                .query(this::overviewRow)
                .list();
    }

    private Overview overviewRow(ResultSet rs, int n) throws SQLException {
        var thread = pair(rs, n);
        var mine = new Mine(thread, Party.of(rs.getString("me")));
        Line last = null;
        String state = null;
        Instant seenAt = null;
        var lastId = rs.getObject("last_id", UUID.class);
        if (lastId != null) {
            last = new Line(
                    lastId,
                    Party.of(rs.getString("last_sender")),
                    rs.getString("last_kind"),
                    seal.open(thread.id(), lastId, rs.getBytes("last_body_sealed"), rs.getString("last_body")),
                    rs.getObject("last_session", UUID.class),
                    null,
                    rs.getTimestamp("last_at").toInstant(),
                    instant(rs, "last_edited"),
                    instant(rs, "last_deleted"),
                    null,
                    rs.getLong("last_version"));
            if (last.sender() == mine.me() && last.kind().equals("text")) {
                var seen = rs.getObject("their_seen", UUID.class);
                var delivered = rs.getObject("their_delivered", UUID.class);
                if (rs.getBoolean("seen_shown") && seen != null && seen.compareTo(lastId) >= 0) {
                    state = "seen";
                    seenAt = instant(rs, "last_seen_at");
                } else {
                    state = delivered != null && delivered.compareTo(lastId) >= 0 ? "delivered" : "sent";
                }
            }
        }
        var muted = instant(rs, "muted_until");
        return new Overview(
                mine,
                last,
                state,
                seenAt,
                rs.getInt("unread"),
                rs.getObject("last_read", UUID.class),
                rs.getBoolean("blocked_by_me"),
                rs.getBoolean("blocked_by_them"),
                new Kept(
                        rs.getTimestamp("pinned_at") != null,
                        muted == null || !muted.isAfter(clock.instant()) ? null : muted,
                        rs.getTimestamp("archived_at") != null,
                        rs.getTimestamp("marked_unread_at") != null));
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        var at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }

    private static final String LINE = """
            select m.id, m.thread_id, m.sender, m.kind, m.body, m.body_sealed, m.session_id, m.reply_to, m.created_at,
                   m.edited_at, m.deleted_at, m.hidden_at, m.version
            from messaging.messages m""";

    /**
     * A page of the thread's messages, newest first, older than {@code before} when it's given. A person never sees a
     * hidden one, nor one they deleted for themselves; an admin reading a reported thread sees all ({@code viewer}
     * null).
     */
    List<Line> messages(UUID threadId, @Nullable UUID before, int limit, @Nullable Party viewer) {
        var sees = viewer == null
                ? ""
                : " and m.hidden_at is null and not exists (select 1 from messaging.removals g"
                        + " where g.message_id = m.id and g.side = '" + viewer.value() + "')";
        return jdbc.sql(LINE + " where m.thread_id = :thread and m.id < :before" + sees
                        + " order by m.id desc limit :n")
                .param("thread", threadId)
                .param("before", before == null ? new UUID(-1, -1) : before)
                .param("n", limit)
                .query(this::line)
                .list();
    }

    /** One of the thread's messages that this side can see: not hidden, and not deleted for themselves. */
    Optional<Line> message(Mine mine, UUID messageId) {
        return jdbc.sql(LINE + " " + """
                         where m.thread_id = :thread and m.id = :id and m.hidden_at is null
                           and not exists (select 1 from messaging.removals g
                                           where g.message_id = m.id and g.side = :side)""")
                .param("thread", mine.id())
                .param("id", messageId)
                .param("side", mine.me().value())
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

    /**
     * Every thread's unread messages together, for the nav, up to 99. A muted conversation adds nothing; one marked
     * unread adds at least one.
     */
    int unreadTotal(UUID user) {
        var total = jdbc.sql("""
                        select coalesce(sum(case when coalesce(k.muted_until > :now, false) then 0
                                   else greatest(%s, case when k.marked_unread_at is null then 0 else 1 end) end), 0)
                        from (select t.id, case when t.renter_id = :user then 'renter' else 'host' end as me
                              from messaging.threads t where t.renter_id = :user or t.host_id = :user) x
                        left join messaging.thread_settings k on k.thread_id = x.id and k.side = x.me""".formatted(UNREAD))
                .param("user", user)
                .param("now", Timestamp.from(clock.instant()))
                .param("none", NONE)
                .query(Long.class)
                .single();
        return (int) Math.min(total, 99);
    }

    /** One sender's writes one at a time, so two at once can't both slip past a limit or a check. */
    void lock(UUID sender) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "messages:" + sender)
                .query()
                .listOfRows();
    }

    /** Refuses to write here while either side blocks or while Trust &amp; Safety has restricted the writer. */
    void requireMayWrite(Mine mine, UUID writer) {
        var blocks = blocks(mine.id());
        if (!blocks.isEmpty()) {
            throw ApiProblem.of(
                    Problem.MESSAGES_BLOCKED,
                    blocks.contains(mine.me())
                            ? "You blocked them. Unblock them to send a message."
                            : "They can't be sent messages here any more.");
        }
        restrictedUntil(writer).ifPresent(until -> {
            throw ApiProblem.of(
                    Problem.MESSAGES_RESTRICTED,
                    "Your messages are restricted for now. You can still read them.",
                    "until",
                    until.toString());
        });
    }

    /**
     * Sends a message: refused while either side blocks, while the sender is restricted, over the limits, or when it
     * looks like contact details, which stay on IdleO. The message and its {@link MessageSent} commit together.
     */
    Line send(Mine mine, UUID sender, String typed, @Nullable UUID sessionId, @Nullable UUID replyTo) {
        requireMayWrite(mine, sender);
        var body = words.clean(typed);
        if (sessionId != null
                && chips(mine.id()).stream().noneMatch(chip -> chip.sessionId().equals(sessionId))) {
            throw ApiProblem.invalid("sessionId", "That session isn't one between you.");
        }
        if (replyTo != null
                && message(mine, replyTo)
                        .filter(quoted -> quoted.kind().equals("text"))
                        .isEmpty()) {
            throw ApiProblem.invalid("replyTo", "That message can't be replied to.");
        }
        return transactions.execute(status -> {
            lock(sender);
            var now = clock.instant();
            limits.check(sender, mine.id(), now);
            words.checkSplit(mine.id(), sender, body, null, now);
            var id = ids.newId();
            jdbc.sql("""
                            insert into messaging.messages
                                (id, thread_id, sender, sender_id, body_sealed, session_id, reply_to, created_at)
                            values (:id, :thread, :sender, :sender_id, :sealed, :session, :reply, :now)""")
                    .param("id", id)
                    .param("thread", mine.id())
                    .param("sender", mine.me().value())
                    .param("sender_id", sender)
                    // Checked for contact details above, then sealed: the words are never in the database plain.
                    .param("sealed", seal.seal(mine.id(), id, body))
                    .param("session", sessionId)
                    .param("reply", replyTo)
                    .param("now", Timestamp.from(now))
                    .update();
            jdbc.sql("update messaging.threads set active_at = :now where id = :thread")
                    .param("now", Timestamp.from(now))
                    .param("thread", mine.id())
                    .update();
            // A new message brings an archived conversation back, for a side that hasn't muted it.
            jdbc.sql("""
                            update messaging.thread_settings set archived_at = null, updated_at = :now
                            where thread_id = :thread and archived_at is not null
                              and coalesce(muted_until <= :now, true)""")
                    .param("thread", mine.id())
                    .param("now", Timestamp.from(now))
                    .update();
            events.publishEvent(new MessageSent(id, mine.id(), sender, mine.other(), sessionId, now));
            return new Line(id, mine.me(), "text", body, sessionId, replyTo, now, null, null, null, 0);
        });
    }

    /** Marks the thread read up to {@code upTo}, one of its messages; see {@link Receipts#read}. */
    boolean markRead(Mine mine, UUID upTo) {
        var inThread = jdbc.sql(
                        "select exists (select 1 from messaging.messages where id = :id and thread_id = :thread)")
                .param("id", upTo)
                .param("thread", mine.id())
                .query(Boolean.class)
                .single();
        if (!inThread) {
            throw ApiProblem.invalid("upTo", "That message isn't in this conversation.");
        }
        return transactions.execute(status -> {
            var changed = receipts.read(mine, upTo, !blocks(mine.id()).isEmpty(), clock.instant());
            if (changed) {
                changedQuietly(mine.id());
            }
            return changed;
        });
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
    void changedQuietly(UUID threadId) {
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
        var id = rs.getObject("id", UUID.class);
        return new Line(
                id,
                Party.of(rs.getString("sender")),
                rs.getString("kind"),
                seal.open(rs.getObject("thread_id", UUID.class), id, rs.getBytes("body_sealed"), rs.getString("body")),
                rs.getObject("session_id", UUID.class),
                rs.getObject("reply_to", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                instant(rs, "edited_at"),
                instant(rs, "deleted_at"),
                instant(rs, "hidden_at"),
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
