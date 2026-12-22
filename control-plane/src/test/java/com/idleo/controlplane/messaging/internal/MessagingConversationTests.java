package com.idleo.controlplane.messaging.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.PersonalData;
import com.idleo.controlplane.RetentionRule;
import com.idleo.controlplane.TestFlags;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.sessions.SessionEnded;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What goes on in a conversation (ADR 0082): a tick moves forward only and never early; a block and a setting silence
 * every signal; editing and deleting have their times; neither an edit nor a number split over messages gets contact
 * details through; a quote never shows what's gone; search stays in the caller's own thread; and the export and erasure
 * cover what's new.
 */
@ControlPlaneTest
class MessagingConversationTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    ApplicationContext context;

    @Autowired
    MessagingListeners listeners;

    @Autowired
    MessagingPersonalData personalData;

    @Autowired
    List<RetentionRule> retention;

    private TestUsers.TestUser renter;
    private TestUsers.TestUser host;
    private UUID thread;

    @BeforeEach
    void setUp() throws Exception {
        TestFlags.runAll(context);
        renter = TestUsers.signUpLasting(mvc, Duration.ofDays(30));
        host = TestUsers.signUpLasting(mvc, Duration.ofDays(30));
        // Past the first week, so the ordinary limits apply.
        jdbc.update(
                "update identity.users set created_at = created_at - interval '30 days' where id in (?, ?)",
                renter.id(),
                host.id());
        thread = threadBetween(renter, host);
    }

    @AfterEach
    void tearDown() {
        clock.reset();
        TestFlags.runAll(context);
    }

    /** The thread a session that ran between them opens. */
    private UUID threadBetween(TestUsers.TestUser one, TestUsers.TestUser other) {
        var laptop = UUID.randomUUID();
        jdbc.update(
                "insert into hosts.hosts (id, owner_user_id, name, status, created_at, updated_at, version, os,"
                        + " agent_version) values (?, ?, 'Gaming laptop', 'active', now(), now(), 0, 'windows',"
                        + " '0.1.0')",
                laptop,
                other.id());
        var ended = clock.instant();
        listeners.on(new SessionEnded(
                UUID.randomUUID(), one.id(), laptop, "COMPLETED", ended.minus(Duration.ofMinutes(5)), ended));
        var opened = "select count(*) from messaging.threads where renter_id = ? and host_id = ?";
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.queryForObject(opened, Integer.class, one.id(), other.id()) == 1);
        return jdbc.queryForObject(
                "select id from messaging.threads where renter_id = ? and host_id = ?",
                UUID.class,
                one.id(),
                other.id());
    }

    private ResultActions as(TestUsers.TestUser user, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", user.bearer()));
    }

    private ResultActions as(TestUsers.TestUser user, MockHttpServletRequestBuilder request, Object body)
            throws Exception {
        return as(user, request.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)));
    }

    private JsonNode json(ResultActions answer) throws Exception {
        return JSON.readTree(answer.andReturn().getResponse().getContentAsString());
    }

    private String at(UUID in) {
        return "/v1/messages/threads/" + in;
    }

    private ResultActions send(TestUsers.TestUser user, String body) throws Exception {
        return send(user, Map.of("body", body));
    }

    private ResultActions send(TestUsers.TestUser user, Map<String, String> body) throws Exception {
        return as(
                user,
                post(at(thread) + "/messages")
                        .header("Idempotency-Key", UUID.randomUUID().toString()),
                body);
    }

    private String sent(TestUsers.TestUser user, String body) throws Exception {
        return json(send(user, body).andExpect(status().isCreated())).get("id").asString();
    }

    /** The message as {@code user} sees it, or null when it isn't there for them. */
    private JsonNode seenBy(TestUsers.TestUser user, String id) throws Exception {
        for (var message : json(as(user, get(at(thread) + "/messages")).andExpect(status().isOk()))
                .get("messages")) {
            if (message.get("id").asString().equals(id)) {
                return message;
            }
        }
        return null;
    }

    private String state(String id) throws Exception {
        return seenBy(renter, id).get("state").asString();
    }

    private ResultActions delivered(TestUsers.TestUser user, String upTo) throws Exception {
        return as(
                user,
                post("/v1/messages/delivered"),
                Map.of("positions", List.of(Map.of("threadId", thread.toString(), "upTo", upTo))));
    }

    private void read(TestUsers.TestUser user, String upTo) throws Exception {
        as(user, post(at(thread) + "/read"), Map.of("upTo", upTo)).andExpect(status().isNoContent());
    }

    private void settings(TestUsers.TestUser user, boolean seenTicks, boolean showOnline) throws Exception {
        as(user, put("/v1/messages/preferences"), Map.of("seenTicks", seenTicks, "showOnline", showOnline))
                .andExpect(status().isOk());
    }

    private JsonNode threadSeenBy(TestUsers.TestUser user) throws Exception {
        return json(as(user, get(at(thread))).andExpect(status().isOk()));
    }

    @Test
    void aTickMovesForwardOnlyAndNeverBeforeItsTime() throws Exception {
        var first = sent(renter, "Is the laptop free tonight?");
        assertThat(state(first)).isEqualTo("sent");
        // Only the other side's messages are ever acknowledged.
        delivered(renter, first).andExpect(status().isBadRequest());
        assertThat(state(first)).isEqualTo("sent");

        delivered(host, first).andExpect(status().isNoContent());
        assertThat(state(first)).isEqualTo("delivered");
        var second = sent(renter, "After nine would do");
        assertThat(state(second)).as("written after what their app has").isEqualTo("sent");

        read(host, first);
        assertThat(state(first)).isEqualTo("seen");
        assertThat(seenBy(renter, first).get("seenAt").asString()).isNotBlank();
        assertThat(state(second)).isEqualTo("sent");

        // Seen implies delivered; an older position moves nothing back.
        read(host, second);
        assertThat(state(second)).isEqualTo("seen");
        delivered(host, first).andExpect(status().isNoContent());
        read(host, first);
        assertThat(state(second)).isEqualTo("seen");
        assertThat(seenBy(host, first).get("state").isNull())
                .as("no tick on their message")
                .isTrue();
    }

    @Test
    void turningSeenTicksOrOnlineOffHidesBothWays() throws Exception {
        var first = sent(renter, "Hello");
        settings(host, false, true);
        read(host, first);
        assertThat(state(first)).as("delivered, never seen").isEqualTo("delivered");
        settings(host, true, true);
        assertThat(state(first)).as("nothing was kept while it was off").isEqualTo("delivered");

        // Mutual: the one who turns it off doesn't see theirs either.
        var answer = sent(host, "Hi");
        read(renter, answer);
        settings(host, false, true);
        assertThat(seenBy(host, answer).get("state").asString()).isEqualTo("delivered");

        as(host, post("/v1/messages/active")).andExpect(status().isNoContent());
        streamOf(host);
        assertThat(threadSeenBy(renter).get("presence").asString()).isEqualTo("online");
        settings(renter, true, false);
        assertThat(threadSeenBy(renter).get("presence").isNull()).isTrue();
        settings(renter, true, true);
        settings(host, false, false);
        assertThat(threadSeenBy(renter).get("presence").isNull()).isTrue();
    }

    private void streamOf(TestUsers.TestUser user) throws Exception {
        as(user, get("/v1/messages/events").accept(MediaType.TEXT_EVENT_STREAM)).andExpect(status().isOk());
    }

    @Test
    void aBlockEndsEverySignalBothWays() throws Exception {
        var first = sent(renter, "Hello");
        var theirs = sent(host, "Hi");
        as(host, post("/v1/messages/active")).andExpect(status().isNoContent());
        streamOf(host);
        as(host, put(at(thread) + "/block")).andExpect(status().isOk());

        read(host, first);
        delivered(host, first).andExpect(status().isNoContent());
        read(renter, theirs);
        assertThat(state(first)).isEqualTo("sent");
        assertThat(seenBy(host, theirs).get("state").asString()).isEqualTo("sent");
        assertThat(threadSeenBy(renter).get("presence").isNull()).isTrue();
        for (var person : List.of(renter, host)) {
            as(person, post(at(thread) + "/typing"), Map.of("typing", true)).andExpect(status().isConflict());
            as(person, put(at(thread) + "/messages/" + first + "/reaction"), Map.of("emoji", "👍"))
                    .andExpect(status().isConflict());
        }
    }

    @Test
    void anEditHasFifteenMinutesAndADeleteForBothAnHour() throws Exception {
        var message = sent(renter, "See you at nine");
        as(renter, patch(at(thread) + "/messages/" + message), Map.of("body", "See you at ten"))
                .andExpect(status().isOk());
        assertThat(seenBy(host, message).get("body").asString()).isEqualTo("See you at ten");
        assertThat(seenBy(host, message).get("editedAt").asString()).isNotBlank();
        // Only its writer's.
        as(host, patch(at(thread) + "/messages/" + message), Map.of("body", "No"))
                .andExpect(status().isNotFound());
        as(host, delete(at(thread) + "/messages/" + message).param("everyone", "true"))
                .andExpect(status().isNotFound());

        clock.advance(Duration.ofMinutes(16));
        as(renter, patch(at(thread) + "/messages/" + message), Map.of("body", "See you at eleven"))
                .andExpect(status().isConflict());
        as(renter, delete(at(thread) + "/messages/" + message).param("everyone", "true"))
                .andExpect(status().isNoContent());
        var gone = seenBy(host, message);
        assertThat(gone.get("deleted").asBoolean()).isTrue();
        assertThat(gone.get("body").asString("")).isEmpty();

        var later = sent(renter, "Another one");
        clock.advance(Duration.ofMinutes(61));
        as(renter, delete(at(thread) + "/messages/" + later).param("everyone", "true"))
                .andExpect(status().isConflict());
        // For oneself, any message at any time, and only there.
        as(host, delete(at(thread) + "/messages/" + later)).andExpect(status().isNoContent());
        assertThat(seenBy(host, later)).isNull();
        assertThat(seenBy(renter, later)).isNotNull();

        // One Trust & Safety hid can't be changed.
        var hidden = sent(renter, "Something else");
        jdbc.update(
                "update messaging.messages set hidden_at = now(), hidden_by = id, hidden_reason = 'test' where id = ?::uuid",
                hidden);
        as(renter, patch(at(thread) + "/messages/" + hidden), Map.of("body", "Nothing"))
                .andExpect(status().isNotFound());
        as(renter, delete(at(thread) + "/messages/" + hidden).param("everyone", "true"))
                .andExpect(status().isNotFound());
    }

    @Test
    void neitherAnEditNorANumberSplitOverMessagesGetsThrough() throws Exception {
        var message = sent(renter, "Call when free");
        as(renter, patch(at(thread) + "/messages/" + message), Map.of("body", "Call me on 98765 43210"))
                .andExpect(status().isUnprocessableContent());
        assertThat(seenBy(host, message).get("body").asString()).isEqualTo("Call when free");

        sent(renter, "98765");
        send(renter, "43210").andExpect(status().isUnprocessableContent());
        as(renter, patch(at(thread) + "/messages/" + message), Map.of("body", "43210"))
                .andExpect(status().isUnprocessableContent());
        // The other person's numbers aren't theirs.
        send(host, "43210").andExpect(status().isCreated());
        clock.advance(Duration.ofMinutes(11));
        send(renter, "43210").andExpect(status().isCreated());
    }

    @Test
    void aQuoteNeverShowsWhatIsGoneAndAReactionIsOneEach() throws Exception {
        var first = sent(host, "The laptop is on");
        var reply = json(send(renter, Map.of("body", "Thanks", "replyTo", first))
                        .andExpect(status().isCreated()))
                .get("id")
                .asString();
        assertThat(seenBy(renter, reply).get("replyTo").get("body").asString()).isEqualTo("The laptop is on");

        jdbc.update(
                "update messaging.messages set hidden_at = now(), hidden_by = id, hidden_reason = 'test' where id = ?::uuid",
                first);
        assertThat(seenBy(renter, reply).get("replyTo").get("body").isNull()).isTrue();
        jdbc.update(
                "update messaging.messages set hidden_at = null, hidden_by = null, hidden_reason = null where id = ?::uuid",
                first);
        as(host, delete(at(thread) + "/messages/" + first).param("everyone", "true"))
                .andExpect(status().isNoContent());
        assertThat(seenBy(renter, reply).get("replyTo").get("body").isNull()).isTrue();

        var reaction = at(thread) + "/messages/" + reply + "/reaction";
        as(host, put(reaction), Map.of("emoji", "👍")).andExpect(status().isOk());
        as(host, put(reaction), Map.of("emoji", "✅")).andExpect(status().isOk());
        assertThat(seenBy(renter, reply).get("reactions")).hasSize(1);
        assertThat(seenBy(renter, reply).get("reactions").get(0).get("emoji").asString())
                .isEqualTo("✅");
        as(host, put(reaction), Map.of("emoji", "🔥")).andExpect(status().isBadRequest());
        as(host, delete(reaction)).andExpect(status().isOk());
        assertThat(seenBy(renter, reply).get("reactions")).isEmpty();
    }

    @Test
    void searchAndEveryOtherCallStayInTheCallersOwnThread() throws Exception {
        var other = TestUsers.signUpLasting(mvc, Duration.ofDays(30));
        var mine = thread;
        sent(renter, "The notebook finished");
        thread = threadBetween(other, host);
        sent(other, "My notebook too");
        thread = mine;

        var found = json(
                as(renter, post(at(mine) + "/search"), Map.of("q", "NOTEBOOK")).andExpect(status().isOk()));
        assertThat(found.get("matches")).hasSize(1);
        assertThat(found.get("matches").get(0).get("body").asString()).isEqualTo("The notebook finished");

        var message = found.get("matches").get(0).get("id").asString();
        as(other, post(at(mine) + "/search"), Map.of("q", "notebook")).andExpect(status().isNotFound());
        as(other, post(at(mine) + "/typing"), Map.of("typing", true)).andExpect(status().isNotFound());
        as(other, put(at(mine) + "/settings"), Map.of("pinned", true)).andExpect(status().isNotFound());
        as(other, delete(at(mine) + "/messages/" + message)).andExpect(status().isNotFound());
        as(other, patch(at(mine) + "/messages/" + message), Map.of("body", "x")).andExpect(status().isNotFound());
        as(other, put(at(mine) + "/messages/" + message + "/reaction"), Map.of("emoji", "👍"))
                .andExpect(status().isNotFound());
        delivered(other, message).andExpect(status().isNotFound());
    }

    @Test
    void howOneSideKeepsAConversationIsTheirsAlone() throws Exception {
        sent(host, "Hello");
        as(renter, put(at(thread) + "/settings"), Map.of("pinned", true, "mute", "always"))
                .andExpect(status().isOk());
        assertThat(threadSeenBy(renter).get("pinned").asBoolean()).isTrue();
        assertThat(threadSeenBy(host).get("pinned").asBoolean()).isFalse();
        assertThat(threadSeenBy(host).get("mutedUntil").isNull()).isTrue();
        var unread = json(as(renter, get("/v1/messages/unread")));
        assertThat(unread.get("unread").asInt())
                .as("muted isn't counted in the nav")
                .isZero();
        assertThat(threadSeenBy(renter).get("unread").asInt()).isOne();

        // Archived, it comes back with a new message, unless muted.
        as(renter, put(at(thread) + "/settings"), Map.of("archived", true)).andExpect(status().isOk());
        sent(host, "Still there?");
        assertThat(threadSeenBy(renter).get("archived").asBoolean()).isTrue();
        as(renter, put(at(thread) + "/settings"), Map.of("mute", "off")).andExpect(status().isOk());
        sent(host, "Hello again");
        assertThat(threadSeenBy(renter).get("archived").asBoolean()).isFalse();
    }

    @Test
    @TestFlags.Enforces(Flag.MESSAGES)
    void thePausedSwitchStopsEditingReactingAndTypingAndDeletingGoesOn() throws Exception {
        var message = sent(renter, "Before the pause");
        TestFlags.pause(context, Flag.MESSAGES);
        as(renter, patch(at(thread) + "/messages/" + message), Map.of("body", "During"))
                .andExpect(status().isServiceUnavailable());
        as(host, put(at(thread) + "/messages/" + message + "/reaction"), Map.of("emoji", "👍"))
                .andExpect(status().isServiceUnavailable());
        as(host, post(at(thread) + "/typing"), Map.of("typing", true)).andExpect(status().isServiceUnavailable());
        read(host, message);
        as(renter, delete(at(thread) + "/messages/" + message).param("everyone", "true"))
                .andExpect(status().isNoContent());
    }

    @Test
    void theExportHoldsWhatIsNewAndErasureAndRetentionEmptyIt() throws Exception {
        var first = sent(renter, "First words");
        var theirs = sent(host, "Their words");
        as(renter, patch(at(thread) + "/messages/" + first), Map.of("body", "Better words"))
                .andExpect(status().isOk());
        as(renter, put(at(thread) + "/messages/" + theirs + "/reaction"), Map.of("emoji", "👍"))
                .andExpect(status().isOk());
        delivered(renter, theirs).andExpect(status().isNoContent());
        read(renter, theirs);
        as(renter, put(at(thread) + "/settings"), Map.of("pinned", true)).andExpect(status().isOk());
        as(renter, delete(at(thread) + "/messages/" + theirs)).andExpect(status().isNoContent());
        settings(renter, true, false);

        var export = JSON.writeValueAsString(personalData.export(renter.id()));
        assertThat(export)
                .contains("First words", "Better words", "👍", "seenTicks", "pinnedAt", "removedAt")
                .contains("lastDelivered", "seenAt")
                .doesNotContain("Their words");

        // Words deleted for both are kept 30 days for a report, then emptied.
        var deleted = sent(host, "Delete me");
        as(host, delete(at(thread) + "/messages/" + deleted).param("everyone", "true"))
                .andExpect(status().isNoContent());
        var rule = retention.stream()
                .filter(candidate -> candidate.name().equals("message-deleted-words"))
                .findFirst()
                .orElseThrow();
        var versions = "select count(*) from messaging.message_versions where thread_id = ?";
        rule.apply(clock.instant().plus(Duration.ofDays(29)));
        assertThat(jdbc.queryForObject(versions, Integer.class, thread)).isEqualTo(2);
        rule.apply(clock.instant().plus(Duration.ofDays(31)));
        assertThat(jdbc.queryForObject(versions, Integer.class, thread)).isOne();

        personalData.erase(renter.id(), PersonalData.ErasureStep.DELETE_RECORDS);
        for (var table : List.of("message_versions", "reactions", "removals", "thread_settings")) {
            assertThat(jdbc.queryForObject(
                            "select count(*) from messaging." + table + " where thread_id = ?", Integer.class, thread))
                    .as(table)
                    .isZero();
        }
        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.preferences where user_id = ?", Integer.class, renter.id()))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.seen_marks where thread_id = ? and side = 'renter'"
                                + " and seen_at is not null",
                        Integer.class,
                        thread))
                .isZero();
    }
}
