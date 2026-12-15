package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.hosts.HostRatings;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Renters rate the sessions they ran (ADR 0028), and hosts see what they said. The rules, in one place:
 *
 * <ul>
 *   <li>only the session's renter rates it, and only once it has ended, having run for at least a minute;
 *   <li>a session has one rating, for the host that ran its last attempt, given within 7 days of the session ending
 *       and changed in place within 7 days of being given; quick tags go with it, good ones with 4 or 5 stars and
 *       problems with 1 to 3 ({@link RatingTag}), and stars moved across that line drop the tags of the other kind;
 *   <li>"Not now" is kept, so the ask stays hidden everywhere and no reminder follows;
 *   <li>a host's average, its stars row by row and its tags are over the ratings of its sessions that ended in the last
 *       90 days, shown only once there are 5 of them. They're worked out once a day ({@code
 *       trust.ratings.refresh-cron}), never on each rating, and every count is rounded down to a multiple of 5 (a tag
 *       or a row under 5 is left out), so a host can't learn one renter's stars from how the figures move after a
 *       session. A host never sees who rated it or what they wrote;
 *   <li>a host lands in the host-quality queue (ADR 0053) when its shown average falls below 3.5 over at least 10
 *       ratings, or 3 problem tags of one kind arrive within 7 days. Nothing beyond the queue is automatic, and stars
 *       never move money.
 * </ul>
 */
@Service
class Ratings implements HostRatings {

    /** A rating can be given this long after its session ended, and changed this long after it was given. */
    static final Duration WINDOW = Duration.ofDays(7);

    /** A host's average is over its sessions that ended this recently. */
    static final Duration AVERAGE_OVER = Duration.ofDays(90);

    /** A host's average is shown only once it's over this many ratings. */
    static final int SHOWN_FROM = 5;

    static final int MAX_COMMENT = 500;

    /** A shown average under this, over at least {@link #LOW_AVERAGE_FROM} ratings, asks an admin to look. */
    static final double LOW_AVERAGE = 3.5;

    static final int LOW_AVERAGE_FROM = 10;

    /** This many problem tags of one kind on one host within {@link #PROBLEM_TAGS_WITHIN} ask an admin to look. */
    static final int PROBLEM_TAGS = 3;

    static final Duration PROBLEM_TAGS_WITHIN = Duration.ofDays(7);

    private final EndedSessions sessions;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final OneAtATime oneAtATime;
    private final Clock clock;
    private final IdGenerator ids;

    Ratings(
            EndedSessions sessions,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            OneAtATime oneAtATime,
            Clock clock,
            IdGenerator ids) {
        this.ids = ids;
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.oneAtATime = oneAtATime;
        this.clock = clock;
    }

    /** A session's rating as its renter sees it; its tags in {@link RatingTag}'s order. */
    record GivenRating(int stars, @Nullable String comment, List<RatingTag> tags, Instant ratedAt, Instant changedAt) {}

    /**
     * Where a session stands: whether it can be rated or its rating changed now, until when, its rating if it has one,
     * and whether its renter said "Not now".
     *
     * @param rateableUntil when giving or changing its rating closes; null if it can never be rated
     */
    record Standing(
            UUID sessionId,
            boolean rateable,
            @Nullable Instant rateableUntil,
            @Nullable GivenRating rating,
            boolean dismissed) {}

    /** What happened when a renter rated a session. */
    sealed interface Outcome {
        record Rated(Standing standing) implements Outcome {}

        /** Not their session, or it hasn't ended. */
        record NotFound() implements Outcome {}

        /** It didn't run for a minute: there's nothing to rate. */
        record NotRateable() implements Outcome {}

        /** Too late: more than 7 days after it ended, or after the rating was given. */
        record Closed(Instant closedAt) implements Outcome {}

        /** A tag of the other kind for these stars. */
        record WrongTags(List<RatingTag> tags) implements Outcome {}
    }

    /** The renter's session's standing; empty if it isn't theirs or hasn't ended. */
    Optional<Standing> standing(UUID renterId, UUID sessionId) {
        return sessions.ofRenter(renterId, sessionId).map(session -> standing(session, find(sessionId)));
    }

    /** The session's rating, for an admin; null if it has none. */
    @Nullable
    GivenRating given(UUID sessionId) {
        return find(sessionId);
    }

    /**
     * Gives the session its rating, or changes the one it has.
     *
     * @param tags the quick tags it has from now; null keeps the ones it had that still fit the stars
     */
    Outcome rate(UUID renterId, UUID sessionId, int stars, @Nullable String comment, @Nullable Set<RatingTag> tags) {
        if (stars < 1 || stars > 5) {
            throw new IllegalArgumentException("a rating is 1 to 5 stars");
        }
        var text = comment == null || comment.isBlank() ? null : comment.strip();
        if (text != null && text.length() > MAX_COMMENT) {
            throw new IllegalArgumentException("a comment is at most " + MAX_COMMENT + " characters");
        }
        if (tags != null) {
            var wrong = tags.stream().filter(tag -> !tag.fits(stars)).sorted().toList();
            if (!wrong.isEmpty()) {
                return new Outcome.WrongTags(wrong);
            }
        }
        return Objects.requireNonNull(transactions.execute(status -> {
            var session = sessions.lockOfRenter(renterId, sessionId).orElse(null);
            if (session == null) {
                return new Outcome.NotFound();
            }
            if (!session.ranAMinute()) {
                return new Outcome.NotRateable();
            }
            var existing = find(sessionId);
            var until = until(session, existing);
            var now = now();
            if (!now.isBefore(until)) {
                return new Outcome.Closed(until);
            }
            if (existing == null) {
                jdbc.sql("""
                                insert into trust.ratings
                                    (session_id, renter_id, host_id, stars, comment, rated_at, changed_at)
                                values (:sessionId, :renterId, :hostId, :stars, :comment, :now, :now)
                                """)
                        .param("sessionId", sessionId)
                        .param("renterId", renterId)
                        .param("hostId", session.hostId())
                        .param("stars", stars)
                        .param("comment", text)
                        .param("now", Timestamp.from(now))
                        .update();
            } else {
                jdbc.sql("""
                                update trust.ratings set stars = :stars, comment = :comment, changed_at = :now
                                where session_id = :sessionId
                                """)
                        .param("stars", stars)
                        .param("comment", text)
                        .param("now", Timestamp.from(now))
                        .param("sessionId", sessionId)
                        .update();
            }
            var had = existing == null ? EnumSet.noneOf(RatingTag.class) : toSet(existing.tags());
            // A copy either way: `had` is what to compare against.
            var keep = toSet(tags != null ? tags : had);
            keep.removeIf(tag -> !tag.fits(stars));
            retag(sessionId, had, keep, now);
            var added = EnumSet.copyOf(keep);
            added.removeAll(had);
            if (added.stream().anyMatch(tag -> tag.kind() == RatingTag.Kind.PROBLEM)) {
                lookAtProblemTags(Objects.requireNonNull(session.hostId()), now);
            }
            return new Outcome.Rated(standing(session, find(sessionId)));
        }));
    }

    /** "Not now": the session's ask is hidden on every device, and no reminder follows. False if it isn't theirs. */
    boolean dismiss(UUID renterId, UUID sessionId) {
        if (sessions.ofRenter(renterId, sessionId).isEmpty()) {
            return false;
        }
        jdbc.sql("""
                        insert into trust.rating_dismissals (session_id, renter_id, dismissed_at)
                        values (:sessionId, :renterId, :now)
                        on conflict (session_id) do nothing
                        """)
                .param("sessionId", sessionId)
                .param("renterId", renterId)
                .param("now", Timestamp.from(now()))
                .update();
        return true;
    }

    @Override
    public Map<UUID, HostRatings.Rating> of(Collection<UUID> hostIds) {
        var rated = new HashMap<UUID, HostRatings.Rating>();
        if (hostIds.isEmpty()) {
            return rated;
        }
        var stars = new HashMap<UUID, List<StarCount>>();
        jdbc.sql("""
                        select host_id, stars, count_at_least from trust.host_rating_stars
                        where host_id in (:hostIds) order by stars desc
                        """).param("hostIds", hostIds).query(rs -> {
            stars.computeIfAbsent(rs.getObject("host_id", UUID.class), id -> new ArrayList<>())
                    .add(new StarCount(rs.getInt("stars"), rs.getInt("count_at_least")));
        });
        var tags = new HashMap<UUID, List<TagCount>>();
        jdbc.sql("""
                        select host_id, tag, count_at_least from trust.host_rating_tags
                        where host_id in (:hostIds) order by count_at_least desc, tag
                        """).param("hostIds", hostIds).query(rs -> {
            var tag = RatingTag.of(rs.getString("tag"));
            if (tag.isPresent()) {
                var known = tag.get();
                tags.computeIfAbsent(rs.getObject("host_id", UUID.class), id -> new ArrayList<>())
                        .add(new TagCount(
                                known.key(), known.kind() == RatingTag.Kind.GOOD, rs.getInt("count_at_least")));
            }
        });
        jdbc.sql("""
                        select host_id, average_stars, count_at_least from trust.host_ratings
                        where host_id in (:hostIds)
                        """).param("hostIds", hostIds).query(rs -> {
            var hostId = rs.getObject("host_id", UUID.class);
            rated.put(
                    hostId,
                    new HostRatings.Rating(
                            rs.getBigDecimal("average_stars"),
                            rs.getInt("count_at_least"),
                            everyRow(stars.getOrDefault(hostId, List.of())),
                            tags.getOrDefault(hostId, List.of())));
        });
        return rated;
    }

    @Override
    public Map<UUID, Stars> starsOf(Collection<UUID> hostIds) {
        var stars = new HashMap<UUID, Stars>();
        if (hostIds.isEmpty()) {
            return stars;
        }
        jdbc.sql("""
                        select r.host_id, count(*) as n, sum(r.stars) as total
                        from trust.ratings r join trust.ended_sessions s on s.session_id = r.session_id
                        where r.host_id in (:hostIds) and s.ended_at >= :since
                        group by r.host_id
                        """)
                .param("hostIds", hostIds)
                .param("since", Timestamp.from(now().minus(AVERAGE_OVER)))
                .query(rs -> {
                    stars.put(rs.getObject("host_id", UUID.class), new Stars(rs.getInt("n"), rs.getInt("total")));
                });
        return stars;
    }

    /** The daily refresh of what hosts see (ADR 0028). */
    @Scheduled(cron = "${trust.ratings.refresh-cron}", zone = "${trust.ratings.zone}")
    void daily() {
        // One instance at a time (ADR 0047): two refreshes at once would each insert every host's row.
        oneAtATime.run("trust:host-ratings", this::refreshHostRatings);
    }

    /**
     * Works out every host's shown rating afresh, in one transaction: the mean of its last 90 days' ratings to one
     * decimal and their count rounded down to a multiple of 5, for each host with at least 5; how many gave each number
     * of stars and tapped each tag, each rounded down the same way and kept from 5; and a host-quality item for each
     * shown average under 3.5 over at least 10 ratings.
     */
    void refreshHostRatings() {
        var now = now();
        var since = Timestamp.from(now.minus(AVERAGE_OVER));
        transactions.executeWithoutResult(status -> {
            // The stars and tags rows go with their host's (on delete cascade).
            jdbc.sql("delete from trust.host_ratings").update();
            jdbc.sql("""
                            insert into trust.host_ratings (host_id, average_stars, count_at_least, refreshed_at)
                            select r.host_id, round(avg(r.stars), 1), (count(*) / 5) * 5, :now
                            from trust.ratings r join trust.ended_sessions s on s.session_id = r.session_id
                            where s.ended_at >= :since
                            group by r.host_id
                            having count(*) >= :shownFrom
                            """)
                    .param("now", Timestamp.from(now))
                    .param("since", since)
                    .param("shownFrom", SHOWN_FROM)
                    .update();
            jdbc.sql("""
                            insert into trust.host_rating_stars (host_id, stars, count_at_least)
                            select r.host_id, r.stars, (count(*) / 5) * 5
                            from trust.ratings r join trust.ended_sessions s on s.session_id = r.session_id
                            where s.ended_at >= :since
                              and r.host_id in (select host_id from trust.host_ratings)
                            group by r.host_id, r.stars
                            having count(*) >= :shownFrom
                            """).param("since", since).param("shownFrom", SHOWN_FROM).update();
            jdbc.sql("""
                            insert into trust.host_rating_tags (host_id, tag, count_at_least)
                            select r.host_id, t.tag, (count(*) / 5) * 5
                            from trust.rating_tags t
                            join trust.ratings r on r.session_id = t.session_id
                            join trust.ended_sessions s on s.session_id = r.session_id
                            where s.ended_at >= :since
                              and r.host_id in (select host_id from trust.host_ratings)
                            group by r.host_id, t.tag
                            having count(*) >= :shownFrom
                            """).param("since", since).param("shownFrom", SHOWN_FROM).update();
            // The shown average, over the ratings it's really the mean of (not the rounded count).
            jdbc.sql("""
                            select h.host_id, h.average_stars
                            from trust.host_ratings h
                            where h.average_stars < :low
                              and (select count(*) from trust.ratings r
                                   join trust.ended_sessions s on s.session_id = r.session_id
                                   where r.host_id = h.host_id and s.ended_at >= :since) >= :from
                            """)
                    .param("low", LOW_AVERAGE)
                    .param("since", since)
                    .param("from", LOW_AVERAGE_FROM)
                    .query((rs, n) -> {
                        open(
                                rs.getObject("host_id", UUID.class),
                                "low-average",
                                "Average " + rs.getBigDecimal("average_stars") + " stars over the last 90 days",
                                now);
                        return n;
                    })
                    .list();
        });
    }

    /** The stars rows from 5 to 1, a row with fewer than 5 ratings as 0, so the host's bars are always five. */
    static List<StarCount> everyRow(List<StarCount> kept) {
        var rows = new ArrayList<StarCount>();
        for (int stars = 5; stars >= 1; stars--) {
            int value = stars;
            rows.add(kept.stream()
                    .filter(row -> row.stars() == value)
                    .findFirst()
                    .orElse(new StarCount(value, 0)));
        }
        return rows;
    }

    /** 3 problem tags of one kind on the host within 7 days open a host-quality item. */
    private void lookAtProblemTags(UUID hostId, Instant now) {
        jdbc
                .sql("""
                        select t.tag, count(*) as n
                        from trust.rating_tags t join trust.ratings r on r.session_id = t.session_id
                        where r.host_id = :hostId and t.tagged_at >= :since and t.tag in (:problems)
                        group by t.tag
                        having count(*) >= :enough
                        order by t.tag
                        """)
                .param("hostId", hostId)
                .param("since", Timestamp.from(now.minus(PROBLEM_TAGS_WITHIN)))
                .param(
                        "problems",
                        EnumSet.allOf(RatingTag.class).stream()
                                .filter(tag -> tag.kind() == RatingTag.Kind.PROBLEM)
                                .map(RatingTag::key)
                                .toList())
                .param("enough", PROBLEM_TAGS)
                .query((rs, n) -> rs.getString("tag") + " " + rs.getInt("n") + " times")
                .list()
                .stream()
                .findFirst()
                .ifPresent(said -> open(hostId, "problem-tags", "Renters said " + said + " in 7 days", now));
    }

    /** Opens the host's quality item, unless one is open already. */
    private void open(UUID hostId, String reason, String detail, Instant now) {
        jdbc.sql("""
                        insert into trust.host_quality_items (id, host_id, reason, detail, opened_at)
                        values (:id, :hostId, :reason, :detail, :now)
                        on conflict do nothing
                        """)
                .param("id", ids.newId())
                .param("hostId", hostId)
                .param("reason", reason)
                .param("detail", detail)
                .param("now", Timestamp.from(now))
                .update();
    }

    private void retag(UUID sessionId, Set<RatingTag> had, Set<RatingTag> keep, Instant now) {
        for (var tag : had) {
            if (!keep.contains(tag)) {
                jdbc.sql("delete from trust.rating_tags where session_id = :sessionId and tag = :tag")
                        .param("sessionId", sessionId)
                        .param("tag", tag.key())
                        .update();
            }
        }
        for (var tag : keep) {
            if (!had.contains(tag)) {
                jdbc.sql("""
                                insert into trust.rating_tags (session_id, tag, tagged_at)
                                values (:sessionId, :tag, :now)
                                """)
                        .param("sessionId", sessionId)
                        .param("tag", tag.key())
                        .param("now", Timestamp.from(now))
                        .update();
            }
        }
    }

    private Standing standing(EndedSessions.EndedSession session, @Nullable GivenRating rating) {
        var dismissed = jdbc.sql("select count(*) from trust.rating_dismissals where session_id = :sessionId")
                        .param("sessionId", session.sessionId())
                        .query(Integer.class)
                        .single()
                > 0;
        if (!session.ranAMinute()) {
            return new Standing(session.sessionId(), false, null, rating, dismissed);
        }
        var until = until(session, rating);
        return new Standing(session.sessionId(), now().isBefore(until), until, rating, dismissed);
    }

    /** A rating is given within 7 days of the session ending, and changed within 7 days of being given. */
    private static Instant until(EndedSessions.EndedSession session, @Nullable GivenRating rating) {
        return (rating == null ? session.endedAt() : rating.ratedAt()).plus(WINDOW);
    }

    private @Nullable GivenRating find(UUID sessionId) {
        var tags = jdbc
                .sql("select tag from trust.rating_tags where session_id = :sessionId")
                .param("sessionId", sessionId)
                .query(String.class)
                .list()
                .stream()
                .flatMap(tag -> RatingTag.of(tag).stream())
                .sorted(Comparator.naturalOrder())
                .toList();
        return jdbc.sql("select stars, comment, rated_at, changed_at from trust.ratings where session_id = :sessionId")
                .param("sessionId", sessionId)
                .query((rs, n) -> new GivenRating(
                        rs.getInt("stars"),
                        rs.getString("comment"),
                        tags,
                        rs.getTimestamp("rated_at").toInstant(),
                        rs.getTimestamp("changed_at").toInstant()))
                .optional()
                .orElse(null);
    }

    private static EnumSet<RatingTag> toSet(Collection<RatingTag> tags) {
        return tags.isEmpty() ? EnumSet.noneOf(RatingTag.class) : EnumSet.copyOf(tags);
    }

    /** Now, to the microsecond PostgreSQL stores, so a returned time equals the stored one. */
    private Instant now() {
        return Instant.now(clock);
    }
}
