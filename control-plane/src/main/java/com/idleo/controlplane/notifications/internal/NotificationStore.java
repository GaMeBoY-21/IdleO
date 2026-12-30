package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.IdGenerator;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Every message a person was told, with explicit SQL (ADR 0009). A message is made once for each event
 * ({@code dedupe_key}), so an event delivered twice changes nothing the second time.
 */
@Repository
class NotificationStore {

    /** One stored message. {@code emailSentAt} and {@code emailClaimedAt} say how far its email got. */
    record Stored(
            UUID id,
            UUID userId,
            String kind,
            Message message,
            Instant createdAt,
            boolean inApp,
            boolean emailWanted,
            @Nullable Instant readAt,
            @Nullable Instant emailClaimedAt,
            @Nullable Instant emailSentAt,
            @Nullable Instant heldUntil) {}

    /**
     * Whose list a notice is in (ADR 0026's addendum): the person's own, on the renter app and the host site alike, or the
     * console's, on the admin site alone. Everything about a list is about one of the two.
     */
    enum Side {
        PERSON,
        CONSOLE
    }

    /** Whether a row is on the side asked for: by its link, as {@link Message} says it. */
    private static final String ON_SIDE = "starts_with(link, '" + Message.CONSOLE + "') = :console";

    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final Clock clock;

    NotificationStore(JdbcClient jdbc, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
    }

    /** Makes the message, or finds the one this event already made. */
    Stored make(
            UUID userId, NotificationKind kind, String dedupeKey, Message message, boolean inApp, boolean emailWanted) {
        jdbc.sql("""
                        insert into notifications.notifications
                            (id, user_id, kind, dedupe_key, title, body, link, site, created_at, in_app, email_wanted)
                        values (:id, :user, :kind, :key, :title, :body, :link, :site, :now, :inApp, :email)
                        on conflict (user_id, dedupe_key) do nothing
                        """)
                .param("id", ids.newId())
                .param("user", userId)
                .param("kind", kind.slug())
                .param("key", dedupeKey)
                .param("title", message.title())
                .param("body", message.body())
                .param("link", message.link())
                .param("site", message.site().code())
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("inApp", inApp)
                .param("email", emailWanted)
                .update();
        return jdbc.sql("select * from notifications.notifications where user_id = :user and dedupe_key = :key")
                .param("user", userId)
                .param("key", dedupeKey)
                .query(NotificationStore::stored)
                .single();
    }

    Optional<Stored> find(UUID id) {
        return jdbc.sql("select * from notifications.notifications where id = :id")
                .param("id", id)
                .query(NotificationStore::stored)
                .optional();
    }

    /** The person's in-app messages on one side, newest first, after {@code after} when given. */
    List<Stored> page(UUID userId, Side side, @Nullable UUID after, int limit) {
        return jdbc.sql("""
                        select * from notifications.notifications
                        where user_id = :user and in_app and %s
                          and (cast(:after as uuid) is null or id < cast(:after as uuid))
                        order by id desc
                        limit :limit
                        """.formatted(ON_SIDE))
                .param("console", side == Side.CONSOLE)
                .param("user", userId)
                .param("after", after)
                .param("limit", limit)
                .query(NotificationStore::stored)
                .list();
    }

    int unread(UUID userId, Side side) {
        return jdbc.sql("""
                        select count(*) from notifications.notifications
                        where user_id = :user and in_app and read_at is null and %s
                        """.formatted(ON_SIDE))
                .param("user", userId)
                .param("console", side == Side.CONSOLE)
                .query(Integer.class)
                .single();
    }

    /** Marks just this one of the person's messages on that side read. */
    void markOneRead(UUID userId, Side side, UUID id) {
        jdbc.sql("""
                        update notifications.notifications set read_at = :now
                        where user_id = :user and in_app and read_at is null and id = :id and %s
                        """.formatted(ON_SIDE))
                .param("console", side == Side.CONSOLE)
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("user", userId)
                .param("id", id)
                .update();
    }

    /** Marks this person's messages on that side up to and including {@code upTo} read; ones already read keep their time. */
    void markRead(UUID userId, Side side, UUID upTo) {
        jdbc.sql("""
                        update notifications.notifications set read_at = :now
                        where user_id = :user and in_app and read_at is null and id <= :upTo and %s
                        """.formatted(ON_SIDE))
                .param("console", side == Side.CONSOLE)
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("user", userId)
                .param("upTo", upTo)
                .update();
    }

    /**
     * How long a claim holds. A send that's still running after it was killed with its process: the mail library gives up
     * on a silent server in seconds (spring.mail.properties).
     */
    static final Duration CLAIM = Duration.ofMinutes(5);

    /**
     * Takes the right to send this message's email: true for the one caller that gets it, and never again once it was sent
     * or while another holds it. A claim older than {@link #CLAIM} and never marked sent is a send that died: it's taken
     * again, and the email goes with the same Message-ID and idempotency key.
     */
    boolean claimEmail(UUID id) {
        var now = Instant.now(clock);
        return jdbc.sql("""
                                update notifications.notifications set email_claimed_at = :now
                                where id = :id and email_wanted and email_sent_at is null
                                  and (email_claimed_at is null or email_claimed_at <= :stale)
                                """)
                        .param("now", Timestamp.from(now))
                        .param("stale", Timestamp.from(now.minus(CLAIM)))
                        .param("id", id)
                        .update()
                == 1;
    }

    /** Whether this message's email is still to go: false once it was sent. */
    boolean emailOutstanding(UUID id) {
        return jdbc.sql(
                                "select count(*) from notifications.notifications where id = :id and email_wanted and email_sent_at is null")
                        .param("id", id)
                        .query(Long.class)
                        .single()
                == 1;
    }

    void markEmailSent(UUID id) {
        jdbc.sql("update notifications.notifications set email_sent_at = :now where id = :id")
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("id", id)
                .update();
    }

    /** The day's share is used: give the claim back and leave it for {@code until}. */
    void holdEmail(UUID id, Instant until) {
        jdbc.sql("""
                        update notifications.notifications set email_claimed_at = null, email_held_until = :until
                        where id = :id and email_sent_at is null
                        """).param("until", Timestamp.from(until)).param("id", id).update();
    }

    /** Those held whose time has come, oldest first. */
    List<Stored> held(int limit) {
        return jdbc.sql("""
                        select * from notifications.notifications
                        where email_held_until <= :now and email_wanted and email_sent_at is null
                        order by email_held_until
                        limit :limit
                        """)
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("limit", limit)
                .query(NotificationStore::stored)
                .list();
    }

    /** The mail server refused it: give the claim back, so the retry sends it. */
    void releaseEmail(UUID id) {
        jdbc.sql(
                        "update notifications.notifications set email_claimed_at = null where id = :id and email_sent_at is null")
                .param("id", id)
                .update();
    }

    private static Stored stored(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Stored(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("kind"),
                new Message(
                        rs.getString("title"),
                        rs.getString("body"),
                        rs.getString("link"),
                        Message.Site.of(rs.getString("site"))),
                rs.getTimestamp("created_at").toInstant(),
                rs.getBoolean("in_app"),
                rs.getBoolean("email_wanted"),
                instant(rs.getTimestamp("read_at")),
                instant(rs.getTimestamp("email_claimed_at")),
                instant(rs.getTimestamp("email_sent_at")),
                instant(rs.getTimestamp("email_held_until")));
    }

    private static @Nullable Instant instant(@Nullable Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
