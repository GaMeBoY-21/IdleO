package com.idleo.controlplane.messaging.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.PersonalData;
import com.idleo.controlplane.RetentionRule;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestFlags;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.sessions.SessionEnded;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * Messages between renters and hosts (ADR 0078): a thread opens only after a session that ran; only its two sides see
 * it; a send is idempotent and counted unread until read; a report reaches Trust &amp; Safety's queue and its reading is
 * logged; the {@code messages} switch stops sending.
 */
@ControlPlaneTest
class MessagingTests {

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
    MessageReports reports;

    @Autowired
    MessagingPersonalData personalData;

    @Autowired
    Conversations conversations;

    @Autowired
    MessageSealing sealing;

    @Autowired
    java.util.List<RetentionRule> retention;

    private TestUsers.TestUser renter;
    private TestUsers.TestUser host;
    private UUID machine;

    @BeforeEach
    void setUp() throws Exception {
        TestFlags.runAll(context);
        renter = TestUsers.signUpLasting(mvc, Duration.ofDays(30));
        host = TestUsers.signUpLasting(mvc, Duration.ofDays(30));
        machine = laptopOf(host.id());
        // Past the first week, so the ordinary limits apply.
        jdbc.update(
                "update identity.users set created_at = created_at - interval '30 days' where id in (?, ?)",
                renter.id(),
                host.id());
    }

    @AfterEach
    void tearDown() {
        clock.reset();
        TestFlags.runAll(context);
    }

    private UUID laptopOf(UUID owner) {
        var id = UUID.randomUUID();
        var now = Timestamp.from(clock.instant());
        jdbc.update(
                "insert into hosts.hosts (id, owner_user_id, name, status, created_at, updated_at, version, os,"
                        + " agent_version) values (?, ?, 'Gaming laptop', 'active', ?, ?, 0, 'windows', '0.1.0')",
                id,
                owner,
                now,
                now);
        jdbc.update(
                "insert into hosts.host_gpus (host_id, gpu_uuid, model, vram_mb, compute_capability, first_seen_at,"
                        + " last_reported_at)"
                        + " values (?, ?, 'NVIDIA GeForce RTX 4080 Laptop GPU', 12282, '8.9', ?, ?)",
                id,
                "GPU-" + id,
                now,
                now);
        return id;
    }

    /** A session of the renter's on the laptop that ran five minutes and has ended. */
    private UUID ranSession(UUID renterId, UUID hostId) {
        var sessionId = UUID.randomUUID();
        var endedAt = clock.instant();
        listeners.on(new SessionEnded(
                sessionId, renterId, hostId, "COMPLETED", endedAt.minus(Duration.ofMinutes(5)), endedAt));
        return sessionId;
    }

    /** The session's thread, once the listener (which runs after the event, on its own) has opened it. */
    private UUID threadOf(TestUsers.TestUser user, UUID sessionId) throws Exception {
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .until(() ->
                        mvc.perform(get("/v1/messages/sessions/" + sessionId).header("Authorization", user.bearer()))
                                        .andReturn()
                                        .getResponse()
                                        .getStatus()
                                == 200);
        var body = mvc.perform(get("/v1/messages/sessions/" + sessionId).header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return UUID.fromString(JSON.readTree(body).get("id").asString());
    }

    private ResultActions send(TestUsers.TestUser user, UUID thread, String body, String key) throws Exception {
        return mvc.perform(post("/v1/messages/threads/" + thread + "/messages")
                .header("Authorization", user.bearer())
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(java.util.Map.of("body", body))));
    }

    private int unread(TestUsers.TestUser user) throws Exception {
        var body = mvc.perform(get("/v1/messages/unread").header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JSON.readTree(body).get("unread").asInt();
    }

    @Test
    void aThreadOpensOnlyAfterASessionThatRanAndOnlyItsTwoSidesSeeIt() throws Exception {
        mvc.perform(get("/v1/messages/threads").header("Authorization", renter.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.threads.length()").value(0));
        // Nobody starts a thread themselves.
        mvc.perform(post("/v1/messages/threads")
                        .header("Authorization", renter.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().is4xxClientError());

        // Renting your own laptop opens nothing.
        var own = ranSession(host.id(), machine);
        var first = ranSession(renter.id(), machine);
        var second = ranSession(renter.id(), machine);
        var thread = threadOf(renter, first);
        assertThat(threadOf(host, second)).as("one thread for the pair").isEqualTo(thread);
        mvc.perform(get("/v1/messages/threads").header("Authorization", host.bearer()))
                .andExpect(jsonPath("$.threads.length()").value(1));
        mvc.perform(get("/v1/messages/sessions/" + own).header("Authorization", host.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/v1/messages/threads/" + thread).header("Authorization", renter.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.me").value("renter"))
                .andExpect(jsonPath("$.other.username").isString())
                .andExpect(jsonPath("$.gpu").value("NVIDIA GeForce RTX 4080 Laptop GPU"))
                .andExpect(jsonPath("$.sessions.length()").value(2));

        // Another person's thread isn't there for them.
        var stranger = TestUsers.signUp(mvc);
        mvc.perform(get("/v1/messages/threads/" + thread).header("Authorization", stranger.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("/problems/not-found"));
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", stranger.bearer()))
                .andExpect(status().isNotFound());
        send(stranger, thread, "hello", UUID.randomUUID().toString()).andExpect(status().isNotFound());
        mvc.perform(get("/v1/messages/sessions/" + first).header("Authorization", stranger.bearer()))
                .andExpect(status().isNotFound());
    }

    @Test
    void aSendIsIdempotentUnreadUntilReadAndHeldBackWithContactDetails() throws Exception {
        var thread = threadOf(renter, ranSession(renter.id(), machine));
        var key = UUID.randomUUID().toString();

        var sent = send(renter, thread, "  Is the laptop on tonight?  ", key)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.body").value("Is the laptop on tonight?"))
                .andExpect(jsonPath("$.mine").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();
        var again = send(renter, thread, "  Is the laptop on tonight?  ", key)
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(again).as("the same key answers as the first time").isEqualTo(sent);
        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.messages where thread_id = ? and kind = 'text'",
                        Integer.class,
                        thread))
                .isOne();

        assertThat(unread(renter)).as("what you sent, you've read").isZero();
        assertThat(unread(host)).isOne();
        var id = JSON.readTree(sent).get("id").asString();
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", host.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].id").value(id))
                .andExpect(jsonPath("$.messages[0].mine").value(false));
        mvc.perform(post("/v1/messages/threads/" + thread + "/read")
                        .header("Authorization", host.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"upTo\":\"" + id + "\"}"))
                .andExpect(status().isNoContent());
        assertThat(unread(host)).isZero();

        send(
                        host,
                        thread,
                        "Yes, after 9. Call me on 98765 43210",
                        UUID.randomUUID().toString())
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.type").value("/problems/message-holds-contact-details"))
                .andExpect(jsonPath("$.kind").value("phone"));
        send(
                        host,
                        thread,
                        "x".repeat(MessageWords.LONGEST + 1),
                        UUID.randomUUID().toString())
                .andExpect(status().isBadRequest());
        assertThat(unread(renter)).isZero();
    }

    @Test
    void aNewAccountSendsFewerAMinuteAndIsToldWhenToTryAgain() throws Exception {
        var newcomer = TestUsers.signUpLasting(mvc, Duration.ofDays(30));
        var thread = threadOf(newcomer, ranSession(newcomer.id(), machine));
        for (var n = 1; n <= 8; n++) {
            send(newcomer, thread, "Question " + n, UUID.randomUUID().toString())
                    .andExpect(status().isCreated());
        }
        var refused = send(newcomer, thread, "Question nine", UUID.randomUUID().toString())
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.type").value("/problems/too-many-messages"))
                .andReturn()
                .getResponse();
        assertThat(Long.parseLong(refused.getHeader("Retry-After"))).isBetween(1L, 60L);

        // The host, past their first week, has more room.
        for (var n = 1; n <= 9; n++) {
            send(host, thread, "Answer " + n, UUID.randomUUID().toString()).andExpect(status().isCreated());
        }
        clock.advance(Duration.ofMinutes(1).plusSeconds(1));
        send(newcomer, thread, "Question nine", UUID.randomUUID().toString()).andExpect(status().isCreated());
    }

    @Test
    void aBlockStopsSendingBothWaysAndReadingGoesOn() throws Exception {
        var thread = threadOf(renter, ranSession(renter.id(), machine));
        send(renter, thread, "Thanks for the session", UUID.randomUUID().toString())
                .andExpect(status().isCreated());

        mvc.perform(put("/v1/messages/threads/" + thread + "/block").header("Authorization", host.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blockedByMe").value(true));
        send(renter, thread, "Hello?", UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/messages-blocked"));
        send(host, thread, "One more thing", UUID.randomUUID().toString()).andExpect(status().isConflict());
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", renter.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(1));
    }

    @Test
    void aReportReachesTheQueueAndAnAdminsReadingOfTheThreadIsLogged() throws Exception {
        var thread = threadOf(renter, ranSession(renter.id(), machine));
        var sent = send(
                        host,
                        thread,
                        "Pay me outside and I'll give you a discount",
                        UUID.randomUUID().toString())
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        var message = JSON.readTree(sent).get("id").asString();

        var created = mvc.perform(post("/v1/messages/threads/" + thread + "/reports")
                        .header("Authorization", renter.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"pay_outside\",\"messageId\":\"" + message + "\"}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        var report = JSON.readTree(created).get("id").asString();
        mvc.perform(post("/v1/messages/threads/" + thread + "/reports")
                        .header("Authorization", renter.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"spam\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/report-already-open"));

        var item = reports.find(report).orElseThrow();
        assertThat(item.subjectId()).as("the host is the one reported").isEqualTo(host.id());
        assertThat(item.sla()).isEqualTo("message-report");
        assertThat(item.link()).isEqualTo("/admin/message-reports/?id=" + report);

        var admin = TestAdmins.signInAs(mvc, jdbc, clock, "trust_safety");
        mvc.perform(admin.as(get("/admin/v1/message-reports").param("state", "open")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reports[?(@.id == '" + report + "')]").exists());
        mvc.perform(admin.as(get("/admin/v1/message-reports/" + report)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("pay_outside"))
                .andExpect(jsonPath("$.reported").value(host.id().toString()))
                .andExpect(jsonPath("$.body").doesNotExist());

        // The thread takes a reason, and the reading goes in the access log first.
        mvc.perform(admin.as(post("/admin/v1/message-reports/" + report + "/thread"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(admin.as(post("/admin/v1/message-reports/" + report + "/thread"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"checking the reported message\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].id").value(message))
                .andExpect(jsonPath("$.messages[0].reported").value(true));
        assertThat(jdbc.queryForList(
                        "select subject_user_id from identity.personal_data_access where field = 'message_thread'"
                                + " and record_id = ? and reason = 'checking the reported message' and admin_id = ?",
                        UUID.class,
                        thread.toString(),
                        admin.id()))
                .as("in both people's access log")
                .containsExactlyInAnyOrder(renter.id(), host.id());
        // The words stay sealed at rest (ADR 0079): the answer isn't kept for a repeat, so a repeat can't skip the log.
        var key = UUID.randomUUID().toString();
        mvc.perform(admin.as(post("/admin/v1/message-reports/" + report + "/thread"))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"checking it again\"}"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.idempotency_keys where user_id = ? and response_body like ?",
                        Integer.class,
                        admin.id(),
                        "%Pay me outside%"))
                .as("the opened words kept in plain")
                .isZero();
        mvc.perform(admin.as(post("/admin/v1/message-reports/" + report + "/thread"))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"checking it again\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/secret-shown-once"));

        // Hidden from both sides, kept for the admins.
        mvc.perform(admin.as(post("/admin/v1/message-reports/" + report + "/messages/" + message + "/hide"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"asks to pay outside IdleO\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", renter.bearer()))
                .andExpect(jsonPath("$.messages.length()").value(0));

        mvc.perform(admin.as(post("/admin/v1/message-reports/" + report + "/restrict"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"days\":7,\"reason\":\"asks to pay outside IdleO\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("resolved"))
                .andExpect(jsonPath("$.outcome").value("restricted"))
                .andExpect(jsonPath("$.host.restrictedUntil").isString());
        assertThat(reports.find(report.toString()))
                .as("off the queue once decided")
                .isEmpty();
        send(host, thread, "Sorry about that", UUID.randomUUID().toString())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/messages-restricted"));

        // Lifted early, against the restriction's version the report showed: they send again.
        var version = jdbc.queryForObject(
                "select version from messaging.restrictions where user_id = ?", Long.class, host.id());
        mvc.perform(admin.as(get("/admin/v1/message-reports/" + report)))
                .andExpect(jsonPath("$.host.restrictionVersion").value(version));
        mvc.perform(admin.as(post("/admin/v1/message-restrictions/" + host.id() + "/lift"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"apologised, first time\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.restrictedUntil").doesNotExist())
                .andExpect(jsonPath("$.restrictionVersion").doesNotExist());
        send(host, thread, "Sorry about that", UUID.randomUUID().toString()).andExpect(status().isCreated());
    }

    @Test
    void aRenameAndADeletedAccountShowWhereTheyTalk() throws Exception {
        var thread = threadOf(renter, ranSession(renter.id(), machine));
        send(host, thread, "Your job finished early", UUID.randomUUID().toString())
                .andExpect(status().isCreated());
        send(renter, thread, "Thanks, all good", UUID.randomUUID().toString()).andExpect(status().isCreated());
        var latest = jdbc.queryForObject(
                "select id from messaging.messages where thread_id = ? and sender = 'host' order by id desc limit 1",
                UUID.class,
                thread);
        mvc.perform(post("/v1/messages/threads/" + thread + "/read")
                        .header("Authorization", renter.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"upTo\":\"" + latest + "\"}"))
                .andExpect(status().isNoContent());

        // A rename is one line from their side, once, however often the event comes.
        conversations.renamed(host.id(), "new.name");
        conversations.renamed(host.id(), "new.name");
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", renter.bearer()))
                .andExpect(jsonPath("$.messages[?(@.kind == 'renamed')].body").value(contains("new.name")))
                .andExpect(jsonPath("$.messages[?(@.kind == 'renamed')].mine").value(contains(false)));
        assertThat(unread(renter)).as("a rename isn't a message to read").isZero();

        // A deleted account's words go; the line stays, so the other side's history still makes sense. An admin's
        // reason
        // for hiding one of them may quote it, so it goes too.
        send(renter, thread, "Call me on my number", UUID.randomUUID().toString())
                .andExpect(status().isCreated());
        jdbc.update(
                "update messaging.messages set hidden_at = now(), hidden_by = ?,"
                        + " hidden_reason = 'quoted: Call me on my number' where thread_id = ? and sender = 'renter'"
                        + " and id = (select id from messaging.messages where thread_id = ? order by id desc limit 1)",
                UUID.randomUUID(),
                thread,
                thread);
        personalData.erase(renter.id(), PersonalData.ErasureStep.DELETE_RECORDS);
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", host.bearer()))
                .andExpect(jsonPath("$.messages[?(@.kind == 'erased')].body").value(contains("")))
                .andExpect(jsonPath("$.messages[?(@.kind == 'text')].body").value(contains("Your job finished early")));
        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.messages where thread_id = ? and sender = 'renter'"
                                + " and (body_sealed is not null or coalesce(body, '') <> ''"
                                + " or coalesce(hidden_reason, '') <> '')",
                        Integer.class,
                        thread))
                .isZero();
    }

    @Test
    void wordsAreSealedAtRestAndOldPlainOnesGetSealed() throws Exception {
        var thread = threadOf(renter, ranSession(renter.id(), machine));
        send(renter, thread, "Your job finished early", UUID.randomUUID().toString())
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.messages where thread_id = ? and body is null"
                                + " and body_sealed is not null and position('finished'::bytea in body_sealed) = 0",
                        Integer.class,
                        thread))
                .as("stored sealed, never plain")
                .isOne();

        // A line the release before wrote plain is sealed by the backfill, and reads the same either side of it.
        jdbc.update(
                "insert into messaging.messages (id, thread_id, sender, sender_id, body, created_at)"
                        + " values (?, ?, 'renter', ?, 'Written before sealing', ?)",
                UUID.randomUUID(),
                thread,
                renter.id(),
                Timestamp.from(clock.instant()));
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", host.bearer()))
                .andExpect(jsonPath("$.messages[*].body").value(hasItem("Written before sealing")));
        assertThatThrownBy(() -> jdbc.execute("select messaging.refuse_unless_every_message_is_sealed()"))
                .as("the release that drops the plain column can't run yet")
                .hasMessageContaining("in plain words");
        sealing.sealAll();
        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.messages where thread_id = ? and body is not null",
                        Integer.class,
                        thread))
                .isZero();
        assertThat(jdbc.queryForObject("select plain_messages from messaging.sealing_progress", Long.class))
                .isZero();
        jdbc.execute("select messaging.refuse_unless_every_message_is_sealed()");
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", host.bearer()))
                .andExpect(jsonPath("$.messages[*].body")
                        .value(hasItems("Written before sealing", "Your job finished early")));
    }

    @Test
    void aSendsIdempotencyRecordKeepsOnlyTheMessagesIdAndARepeatGetsTheSameAnswer() throws Exception {
        var thread = threadOf(renter, ranSession(renter.id(), machine));
        var key = UUID.randomUUID().toString();
        var first = send(renter, thread, "ok, thanks", key)
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        var sent = JSON.readTree(first).get("id").asString();

        assertThat(jdbc.queryForObject(
                        "select response_body from messaging.idempotency_keys where user_id = ? and idempotency_key = ?",
                        String.class,
                        renter.id(),
                        key))
                .as("the message's id, never its words")
                .isEqualTo(sent);

        send(renter, thread, "ok, thanks", key)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/v1/messages/threads/" + thread + "/messages"))
                .andExpect(content().json(first, JsonCompareMode.STRICT));
        send(renter, thread, "something else", key).andExpect(status().isUnprocessableContent());
        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.messages where thread_id = ? and kind = 'text'",
                        Integer.class,
                        thread))
                .isOne();
    }

    @Test
    void aThreadGoesTwoYearsAfterItsLastMessage() throws Exception {
        var thread = threadOf(renter, ranSession(renter.id(), machine));
        send(renter, thread, "Hello", UUID.randomUUID().toString()).andExpect(status().isCreated());
        var rule = retention.stream()
                .filter(candidate -> candidate.name().equals("message-threads"))
                .findFirst()
                .orElseThrow();

        rule.apply(clock.instant().plus(Duration.ofDays(729)));
        assertThat(jdbc.queryForObject("select count(*) from messaging.threads where id = ?", Integer.class, thread))
                .isOne();
        rule.apply(clock.instant().plus(Duration.ofDays(731)));
        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.messages where thread_id = ?", Integer.class, thread))
                .isZero();
        mvc.perform(get("/v1/messages/threads/" + thread).header("Authorization", renter.bearer()))
                .andExpect(status().isNotFound());
    }

    @Test
    @TestFlags.Enforces(Flag.MESSAGES)
    void thePausedSwitchStopsSendingAndReadingGoesOn() throws Exception {
        var thread = threadOf(renter, ranSession(renter.id(), machine));
        send(renter, thread, "Before the pause", UUID.randomUUID().toString()).andExpect(status().isCreated());

        TestFlags.pause(context, Flag.MESSAGES);
        send(renter, thread, "During the pause", UUID.randomUUID().toString())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.type").value("/problems/paused"))
                .andExpect(jsonPath("$.flag").value("messages"));
        mvc.perform(get("/v1/messages/threads/" + thread).header("Authorization", host.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paused").value(true));
        mvc.perform(get("/v1/messages/threads/" + thread + "/messages").header("Authorization", host.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(1));
    }
}
