package com.idleo.controlplane.trust.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestFlags;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.sessions.SessionEnded;
import com.idleo.controlplane.sessions.SessionNeverRan;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ratings (ADR 0028): only the renter rates, only an ended session that ran a minute, once, changed within 7 days;
 * a host sees its average from 5 ratings, over 90 days, and never who rated it or what they wrote.
 */
@ControlPlaneTest
class RatingTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    Ratings ratings;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    RatingReminders reminders;

    @Autowired
    ApplicationContext context;

    private EndedSessions ended;
    private TestUsers.TestUser renter;

    @BeforeEach
    void setUp() throws Exception {
        ended = new EndedSessions(jdbc, clock);
        renter = TestUsers.signUpLasting(mvc, Duration.ofDays(30));
    }

    @AfterEach
    void resetClock() {
        clock.reset();
        TestFlags.runAll(context);
    }

    /** A session of the renter's on the host that ran {@code ranFor} and ended {@code endedAgo} ago. */
    private UUID endedSession(UUID renterId, UUID hostId, Duration ranFor, Duration endedAgo) {
        var sessionId = UUID.randomUUID();
        var endedAt = clock.instant().minus(endedAgo);
        ended.on(new SessionEnded(sessionId, renterId, hostId, "COMPLETED", endedAt.minus(ranFor), endedAt));
        return sessionId;
    }

    private UUID endedSession(UUID hostId) {
        return endedSession(renter.id(), hostId, Duration.ofMinutes(5), Duration.ofMinutes(1));
    }

    private ResultActions rate(TestUsers.TestUser user, UUID sessionId, String body) throws Exception {
        return mvc.perform(post("/v1/sessions/" + sessionId + "/rating")
                .header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions standing(TestUsers.TestUser user, UUID sessionId) throws Exception {
        return mvc.perform(get("/v1/sessions/" + sessionId + "/rating").header("Authorization", user.bearer()));
    }

    @Test
    void theRenterRatesOnceAndChangesItWithinSevenDays() throws Exception {
        var sessionId = endedSession(UUID.randomUUID());
        standing(renter, sessionId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rateable").value(true))
                .andExpect(jsonPath("$.stars").doesNotExist());

        rate(renter, sessionId, "{\"stars\":4}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rateable").value(true))
                .andExpect(jsonPath("$.stars").value(4))
                .andExpect(jsonPath("$.comment").doesNotExist());
        var ratedAt = Instant.parse(JSON.readTree(
                        standing(renter, sessionId).andReturn().getResponse().getContentAsString())
                .get("ratedAt")
                .asString());

        // A second rating changes the first: one rating a session.
        clock.advance(Duration.ofDays(6));
        rate(renter, sessionId, "{\"stars\":2,\"comment\":\"  Slow to start.  \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stars").value(2))
                .andExpect(jsonPath("$.comment").value("Slow to start."))
                .andExpect(jsonPath("$.ratedAt").value(ratedAt.toString()))
                .andExpect(jsonPath("$.rateableUntil")
                        .value(ratedAt.plus(Ratings.WINDOW).toString()));
        assertThat(jdbcTemplate.queryForObject(
                        "select count(*) from trust.ratings where session_id = ?", Integer.class, sessionId))
                .isOne();

        // Seven days after it was given, it's fixed.
        clock.advance(Duration.ofDays(1).plusMinutes(1));
        rate(renter, sessionId, "{\"stars\":5}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/rating-closed"));
        standing(renter, sessionId)
                .andExpect(jsonPath("$.rateable").value(false))
                .andExpect(jsonPath("$.stars").value(2));
    }

    @Test
    void onlyTheRenterOfAnEndedSessionCanRateIt() throws Exception {
        var sessionId = endedSession(UUID.randomUUID());
        var someoneElse = TestUsers.signUp(mvc);

        rate(someoneElse, sessionId, "{\"stars\":1}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("/problems/not-found"));
        standing(someoneElse, sessionId).andExpect(status().isNotFound());
        // A session trust hasn't seen end, running or not, is not-found too.
        rate(renter, UUID.randomUUID(), "{\"stars\":5}").andExpect(status().isNotFound());
        assertThat(jdbcTemplate.queryForObject(
                        "select count(*) from trust.ratings where session_id = ?", Integer.class, sessionId))
                .isZero();
    }

    @Test
    void aSessionThatDidntRunAMinuteCantBeRated() throws Exception {
        var shortOne = endedSession(renter.id(), UUID.randomUUID(), Duration.ofSeconds(59), Duration.ofMinutes(1));
        rate(renter, shortOne, "{\"stars\":3}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/session-not-rateable"));
        standing(renter, shortOne)
                .andExpect(jsonPath("$.rateable").value(false))
                .andExpect(jsonPath("$.rateableUntil").doesNotExist());

        var exactlyAMinute =
                endedSession(renter.id(), UUID.randomUUID(), Duration.ofSeconds(60), Duration.ofMinutes(1));
        rate(renter, exactlyAMinute, "{\"stars\":3}").andExpect(status().isOk());

        var neverRan = UUID.randomUUID();
        ended.on(new SessionNeverRan(neverRan, renter.id(), "NO_HOST_FREE", clock.instant()));
        rate(renter, neverRan, "{\"stars\":3}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/session-not-rateable"));
    }

    @Test
    void aSessionCanBeRatedOnlyWithinSevenDaysOfEnding() throws Exception {
        var lastWeek = endedSession(renter.id(), UUID.randomUUID(), Duration.ofMinutes(5), Duration.ofDays(7));
        rate(renter, lastWeek, "{\"stars\":4}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/rating-closed"));

        var sixDaysAgo = endedSession(renter.id(), UUID.randomUUID(), Duration.ofMinutes(5), Duration.ofDays(6));
        rate(renter, sixDaysAgo, "{\"stars\":4}").andExpect(status().isOk());
    }

    @Test
    void starsAreOneToFiveAndACommentAtMostFiveHundredCharacters() throws Exception {
        var sessionId = endedSession(UUID.randomUUID());
        for (var body : new String[] {"{\"stars\":0}", "{\"stars\":6}", "{}", "{\"stars\":\"many\"}"}) {
            rate(renter, sessionId, body).andExpect(status().isBadRequest());
        }
        rate(renter, sessionId, "{\"stars\":3,\"comment\":\"" + "x".repeat(501) + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("/problems/validation-failed"));
        rate(renter, sessionId, "{\"stars\":3,\"comment\":\"" + "x".repeat(500) + "\"}")
                .andExpect(status().isOk());
        // A blank comment is no comment.
        rate(renter, sessionId, "{\"stars\":3,\"comment\":\"   \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.comment").doesNotExist());
    }

    @Test
    void aHostSeesItsAverageFromFiveRatingsOverNinetyDaysAndNeverWhoRatedIt() throws Exception {
        var owner = TestUsers.signUp(mvc);
        var hostId = UUID.fromString(JSON.readTree(mvc.perform(post("/v1/hosts")
                                .header("Authorization", owner.bearer())
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"Rated laptop\"}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("id")
                .asString());

        // A rating of a session that ended 91 days ago doesn't count.
        var old = endedSession(renter.id(), hostId, Duration.ofMinutes(5), Duration.ofDays(1));
        rate(renter, old, "{\"stars\":1}").andExpect(status().isOk());
        jdbcTemplate.update(
                "update trust.ended_sessions set ended_at = ended_at - interval '90 days' where session_id = ?", old);

        int[] stars = {5, 5, 5, 4};
        for (int given : stars) {
            var rater = TestUsers.signUp(mvc);
            rate(
                            rater,
                            endedSession(rater.id(), hostId, Duration.ofMinutes(5), Duration.ofMinutes(1)),
                            "{\"stars\":" + given + ",\"comment\":\"secret words from " + rater.id() + "\"}")
                    .andExpect(status().isOk());
        }
        ratings.refreshHostRatings();
        hostView(owner, hostId).andExpect(jsonPath("$.rating").doesNotExist());

        // The fifth rating changes nothing the host sees until the daily refresh.
        var fifth = TestUsers.signUp(mvc);
        rate(fifth, endedSession(fifth.id(), hostId, Duration.ofMinutes(5), Duration.ofMinutes(1)), "{\"stars\":4}")
                .andExpect(status().isOk());
        hostView(owner, hostId).andExpect(jsonPath("$.rating").doesNotExist());
        ratings.refreshHostRatings();
        var body = hostView(owner, hostId)
                .andExpect(jsonPath("$.rating.averageStars").value(4.6))
                .andExpect(jsonPath("$.rating.countAtLeast").value(5))
                .andReturn()
                .getResponse()
                .getContentAsString();
        var list = mvc.perform(get("/v1/hosts").header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.hosts[0].rating.countAtLeast").value(5))
                .andReturn()
                .getResponse()
                .getContentAsString();
        for (var seen : new String[] {body, list}) {
            assertThat(seen)
                    .doesNotContain(
                            "secret words", renter.id().toString(), fifth.id().toString());
        }
    }

    @Test
    void aNewRatingChangesWhatTheHostSeesOnlyAtTheDailyRefreshAndTheCountIsRoundedDownToFives() throws Exception {
        var owner = TestUsers.signUp(mvc);
        var hostId = UUID.fromString(JSON.readTree(mvc.perform(post("/v1/hosts")
                                .header("Authorization", owner.bearer())
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"Daily laptop\"}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("id")
                .asString());
        for (int given : new int[] {5, 5, 5, 5, 5, 4}) {
            var rater = TestUsers.signUp(mvc);
            rate(
                            rater,
                            endedSession(rater.id(), hostId, Duration.ofMinutes(5), Duration.ofMinutes(1)),
                            "{\"stars\":" + given + "}")
                    .andExpect(status().isOk());
        }
        ratings.refreshHostRatings();
        hostView(owner, hostId)
                .andExpect(jsonPath("$.rating.averageStars").value(4.8))
                .andExpect(jsonPath("$.rating.countAtLeast").value(5));

        // One more renter gives 1 star. Until the daily refresh the host sees exactly what it saw, so the 1 can't be
        // read from the change; after it, the average moves and the count still says "5+".
        var seventh = TestUsers.signUp(mvc);
        rate(seventh, endedSession(seventh.id(), hostId, Duration.ofMinutes(5), Duration.ofMinutes(1)), "{\"stars\":1}")
                .andExpect(status().isOk());
        hostView(owner, hostId)
                .andExpect(jsonPath("$.rating.averageStars").value(4.8))
                .andExpect(jsonPath("$.rating.countAtLeast").value(5));
        ratings.refreshHostRatings();
        hostView(owner, hostId)
                .andExpect(jsonPath("$.rating.averageStars").value(4.3))
                .andExpect(jsonPath("$.rating.countAtLeast").value(5));
    }

    private ResultActions hostView(TestUsers.TestUser owner, UUID hostId) throws Exception {
        return mvc.perform(get("/v1/hosts/" + hostId).header("Authorization", owner.bearer()))
                .andExpect(status().isOk());
    }

    @Test
    void anEndedSessionIsRecordedFromTheSessionsModulesEvent() throws Exception {
        var sessionId = UUID.randomUUID();
        var hostId = UUID.randomUUID();
        var endedAt = clock.instant();
        transactions.executeWithoutResult(status -> events.publishEvent(new SessionEnded(
                sessionId, renter.id(), hostId, "COMPLETED", endedAt.minus(Duration.ofMinutes(3)), endedAt)));

        var deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (jdbcTemplate.queryForObject(
                                "select count(*) from trust.ended_sessions where session_id = ?",
                                Integer.class,
                                sessionId)
                        == 0
                && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(jdbcTemplate.queryForMap(
                        "select renter_id, host_id, state from trust.ended_sessions where session_id = ?", sessionId))
                .containsEntry("renter_id", renter.id())
                .containsEntry("host_id", hostId)
                .containsEntry("state", "COMPLETED");
        // Recording it twice changes nothing.
        ended.on(new SessionEnded(sessionId, renter.id(), UUID.randomUUID(), "FAILED", endedAt, endedAt));
        assertThat(jdbcTemplate.queryForObject(
                        "select host_id from trust.ended_sessions where session_id = ?", UUID.class, sessionId))
                .isEqualTo(hostId);
    }

    private UUID newHost(TestUsers.TestUser owner, String name) throws Exception {
        return UUID.fromString(JSON.readTree(mvc.perform(post("/v1/hosts")
                                .header("Authorization", owner.bearer())
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"" + name + "\"}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("id")
                .asString());
    }

    /** A new renter's rating of a session of theirs on the host that ended a minute ago. */
    private void ratedBySomeoneNew(UUID hostId, String body) throws Exception {
        var rater = TestUsers.signUp(mvc);
        rate(rater, endedSession(rater.id(), hostId, Duration.ofMinutes(5), Duration.ofMinutes(1)), body)
                .andExpect(status().isOk());
    }

    private ResultActions dismiss(TestUsers.TestUser user, UUID sessionId) throws Exception {
        return mvc.perform(
                post("/v1/sessions/" + sessionId + "/rating/dismiss").header("Authorization", user.bearer()));
    }

    private List<String> openQualityItems(UUID hostId) {
        return jdbcTemplate.queryForList(
                "select reason from trust.host_quality_items where host_id = ? and closed_at is null",
                String.class,
                hostId);
    }

    private List<UUID> remindedOf(UUID renterId) {
        return jdbcTemplate.queryForList(
                "select session_id from trust.rating_reminders where renter_id = ?", UUID.class, renterId);
    }

    @Test
    void quickTagsGoWithTheirKindOfStarsAndCrossingTheLineDropsTheOtherKind() throws Exception {
        var sessionId = endedSession(UUID.randomUUID());

        rate(renter, sessionId, "{\"stars\":5,\"tags\":[\"stable\",\"fast\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tags[0]").value("fast"))
                .andExpect(jsonPath("$.tags[1]").value("stable"));
        // A problem with 5 stars, or a tag that doesn't exist, is refused and changes nothing.
        for (var body : new String[] {
            "{\"stars\":5,\"tags\":[\"slow\"]}",
            "{\"stars\":2,\"tags\":[\"fast\"]}",
            "{\"stars\":4,\"tags\":[\"rude\"]}"
        }) {
            rate(renter, sessionId, body)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("/problems/validation-failed"));
        }
        standing(renter, sessionId)
                .andExpect(jsonPath("$.stars").value(5))
                .andExpect(jsonPath("$.tags.length()").value(2));

        // 4 stars keeps the good tags when none are sent; 2 drops them.
        rate(renter, sessionId, "{\"stars\":4}")
                .andExpect(jsonPath("$.tags.length()").value(2));
        rate(renter, sessionId, "{\"stars\":2}")
                .andExpect(jsonPath("$.tags.length()").value(0));
        rate(renter, sessionId, "{\"stars\":2,\"tags\":[\"slow-to-start\"]}")
                .andExpect(jsonPath("$.tags[0]").value("slow-to-start"));
        rate(renter, sessionId, "{\"stars\":3}").andExpect(jsonPath("$.tags[0]").value("slow-to-start"));
        // An empty list clears them.
        rate(renter, sessionId, "{\"stars\":3,\"tags\":[]}")
                .andExpect(jsonPath("$.tags.length()").value(0));
    }

    @Test
    void tagsChangeOnlyWithinTheRatingsSevenDays() throws Exception {
        var sessionId = endedSession(UUID.randomUUID());
        rate(renter, sessionId, "{\"stars\":4,\"tags\":[\"fast\"]}").andExpect(status().isOk());

        clock.advance(Duration.ofDays(6));
        rate(renter, sessionId, "{\"stars\":4,\"tags\":[\"fast\",\"as-described\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tags.length()").value(2));

        clock.advance(Duration.ofDays(1).plusMinutes(1));
        rate(renter, sessionId, "{\"stars\":4,\"tags\":[]}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/rating-closed"));
        standing(renter, sessionId).andExpect(jsonPath("$.tags.length()").value(2));
    }

    @Test
    void notNowIsKeptOnTheServerTwiceIsOnceAndOnlyTheRenterCanSayIt() throws Exception {
        var sessionId = endedSession(UUID.randomUUID());
        standing(renter, sessionId).andExpect(jsonPath("$.dismissed").value(false));

        dismiss(renter, sessionId).andExpect(status().isNoContent());
        dismiss(renter, sessionId).andExpect(status().isNoContent());
        standing(renter, sessionId)
                .andExpect(jsonPath("$.dismissed").value(true))
                .andExpect(jsonPath("$.rateable").value(true));
        assertThat(jdbcTemplate.queryForObject(
                        "select count(*) from trust.rating_dismissals where session_id = ?", Integer.class, sessionId))
                .isOne();

        dismiss(TestUsers.signUp(mvc), sessionId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("/problems/not-found"));
        dismiss(renter, UUID.randomUUID()).andExpect(status().isNotFound());
        // It can still be rated from the session's page.
        rate(renter, sessionId, "{\"stars\":5}").andExpect(status().isOk());
    }

    @Test
    void aHostSeesItsStarsRowByRowAndItsTagsRoundedDownToFivesAndOnlyFromFive() throws Exception {
        var owner = TestUsers.signUp(mvc);
        var hostId = newHost(owner, "Tagged laptop");
        for (int i = 0; i < 7; i++) {
            ratedBySomeoneNew(
                    hostId,
                    i < 4 ? "{\"stars\":5,\"tags\":[\"fast\",\"stable\"]}" : "{\"stars\":5,\"tags\":[\"fast\"]}");
        }
        ratedBySomeoneNew(hostId, "{\"stars\":2,\"tags\":[\"slow\"]}");
        ratings.refreshHostRatings();

        hostView(owner, hostId)
                .andExpect(jsonPath("$.rating.countAtLeast").value(5))
                .andExpect(jsonPath("$.rating.stars.length()").value(5))
                .andExpect(jsonPath("$.rating.stars[0].stars").value(5))
                .andExpect(jsonPath("$.rating.stars[0].countAtLeast").value(5))
                .andExpect(jsonPath("$.rating.stars[3].stars").value(2))
                .andExpect(jsonPath("$.rating.stars[3].countAtLeast").value(0))
                // fast 7 times shows as 5; stable 4 times and slow once aren't shown at all.
                .andExpect(jsonPath("$.rating.tags.length()").value(1))
                .andExpect(jsonPath("$.rating.tags[0].tag").value("fast"))
                .andExpect(jsonPath("$.rating.tags[0].good").value(true))
                .andExpect(jsonPath("$.rating.tags[0].countAtLeast").value(5));
    }

    @Test
    void aLowAverageOverTenRatingsAsksAnAdminToLook() throws Exception {
        var hostId = newHost(TestUsers.signUp(mvc), "Low laptop");
        for (int i = 0; i < 9; i++) {
            ratedBySomeoneNew(hostId, "{\"stars\":3}");
        }
        ratings.refreshHostRatings();
        assertThat(openQualityItems(hostId)).as("9 ratings are too few").isEmpty();

        ratedBySomeoneNew(hostId, "{\"stars\":3}");
        ratings.refreshHostRatings();
        assertThat(openQualityItems(hostId)).containsExactly("low-average");
        // The next refresh doesn't open a second.
        ratings.refreshHostRatings();
        assertThat(openQualityItems(hostId)).hasSize(1);

        var fine = newHost(TestUsers.signUp(mvc), "Fine laptop");
        for (int i = 0; i < 10; i++) {
            ratedBySomeoneNew(fine, i < 5 ? "{\"stars\":4}" : "{\"stars\":3}");
        }
        ratings.refreshHostRatings();
        assertThat(openQualityItems(fine)).as("3.5 is not below 3.5").isEmpty();
    }

    @Test
    void threeProblemTagsOfOneKindWithinSevenDaysAskAnAdminToLook() throws Exception {
        var hostId = newHost(TestUsers.signUp(mvc), "Slow laptop");
        ratedBySomeoneNew(hostId, "{\"stars\":2,\"tags\":[\"slow\"]}");
        clock.advance(Duration.ofDays(7).plusMinutes(1));
        ratedBySomeoneNew(hostId, "{\"stars\":2,\"tags\":[\"slow\"]}");
        ratedBySomeoneNew(hostId, "{\"stars\":1,\"tags\":[\"disconnected\"]}");
        ratedBySomeoneNew(hostId, "{\"stars\":2,\"tags\":[\"slow\"]}");
        assertThat(openQualityItems(hostId))
                .as("the first slow is older than 7 days, and disconnected is another kind")
                .isEmpty();

        ratedBySomeoneNew(hostId, "{\"stars\":3,\"tags\":[\"slow\"]}");
        assertThat(openQualityItems(hostId)).containsExactly("problem-tags");
        assertThat(jdbcTemplate.queryForObject(
                        "select detail from trust.host_quality_items where host_id = ?", String.class, hostId))
                .contains("slow 3 times");
    }

    @Test
    void oneReminderAnHourAfterASessionOfTenMinutesAtMostOneADayAndNeverAfterNotNow() throws Exception {
        var host = UUID.randomUUID();
        var tooShort = endedSession(renter.id(), host, Duration.ofMinutes(9), Duration.ofHours(2));
        var tooSoon = endedSession(renter.id(), host, Duration.ofMinutes(10), Duration.ofMinutes(59));
        var rated = endedSession(renter.id(), host, Duration.ofMinutes(30), Duration.ofHours(3));
        rate(renter, rated, "{\"stars\":5}").andExpect(status().isOk());
        var dismissed = endedSession(renter.id(), host, Duration.ofMinutes(30), Duration.ofHours(3));
        dismiss(renter, dismissed).andExpect(status().isNoContent());
        reminders.send();
        assertThat(remindedOf(renter.id())).isEmpty();

        var due = endedSession(renter.id(), host, Duration.ofMinutes(10), Duration.ofHours(1));
        var alsoDue = endedSession(renter.id(), host, Duration.ofMinutes(20), Duration.ofHours(2));
        reminders.send();
        assertThat(remindedOf(renter.id()))
                .as("the latest of the day's sessions, once")
                .containsExactly(due);
        reminders.send();
        assertThat(remindedOf(renter.id())).containsExactly(due);

        // A day later the others ended too long ago; a new one is asked about.
        clock.advance(Duration.ofDays(1).plusMinutes(1));
        reminders.send();
        assertThat(remindedOf(renter.id())).containsExactly(due);
        var tomorrow = endedSession(renter.id(), host, Duration.ofMinutes(15), Duration.ofHours(1));
        reminders.send();
        assertThat(remindedOf(renter.id())).containsExactlyInAnyOrder(due, tomorrow);
        assertThat(List.of(tooShort, tooSoon, rated, dismissed, alsoDue))
                .doesNotContainAnyElementsOf(remindedOf(renter.id()));
    }

    @Test
    @TestFlags.Enforces(Flag.RATINGS)
    void pausedRatingsRefuseRatingsTagsAndNotNowAndSendNoReminderButStillRead() throws Exception {
        var sessionId = endedSession(renter.id(), UUID.randomUUID(), Duration.ofMinutes(30), Duration.ofHours(2));
        TestFlags.pause(context, Flag.RATINGS);

        for (var body : new String[] {"{\"stars\":5}", "{\"stars\":5,\"tags\":[\"fast\"]}"}) {
            rate(renter, sessionId, body)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.type").value("/problems/paused"))
                    .andExpect(jsonPath("$.flag").value("ratings"));
        }
        dismiss(renter, sessionId).andExpect(status().isServiceUnavailable());
        standing(renter, sessionId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paused").value(true))
                .andExpect(jsonPath("$.rateable").value(true));
        assertThat(reminders.send()).isZero();
        assertThat(remindedOf(renter.id())).isEmpty();

        TestFlags.runAll(context);
        standing(renter, sessionId).andExpect(jsonPath("$.paused").value(false));
        reminders.send();
        assertThat(remindedOf(renter.id())).containsExactly(sessionId);
        rate(renter, sessionId, "{\"stars\":5,\"tags\":[\"fast\"]}").andExpect(status().isOk());
    }
}
