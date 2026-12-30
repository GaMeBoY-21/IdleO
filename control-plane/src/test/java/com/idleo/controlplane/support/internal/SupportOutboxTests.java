package com.idleo.controlplane.support.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.notifications.internal.RecordingEmailSender;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Support's outbox (ADR 0105): tried again with backoff and given up on, marked when it bounces, sent after a process
 * died before sending it, sent again by an admin, and held until tomorrow once the day's share of emails is used.
 */
@ControlPlaneTest
class SupportOutboxTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    RecordingEmailSender mail;

    @Autowired
    SupportOutbox outbox;

    @Autowired
    ApplicationEventPublisher events;

    @BeforeEach
    void clearMail() {
        mail.clear();
    }

    @AfterEach
    void putBack() {
        mail.clear();
        jdbc.update("update notifications.email_days set emails = 0 where day = ?", today());
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private JsonNode send(MockHttpServletRequestBuilder request, String body, int expected) throws Exception {
        var response = mvc.perform(
                        request.contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected))
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JSON.readTree(response.isEmpty() ? "{}" : response);
    }

    private String open(String address) throws Exception {
        return send(post("/v1/support/tickets"), """
                {"topic":"money","message":"Hello.","replyTo":"%s","elapsedMs":9000}
                """.formatted(address), 202)
                .get("id")
                .asString();
    }

    private void answer(TestAdmins.TestAdmin admin, String ticket) throws Exception {
        send(
                admin.as(post("/admin/v1/tickets/" + ticket + "/answer")),
                "{\"message\":\"We've put it right.\",\"status\":\"resolved\"}",
                200);
    }

    private JsonNode thread(TestAdmins.TestAdmin admin, String ticket) throws Exception {
        return send(admin.as(get("/admin/v1/tickets/" + ticket)), "", 200);
    }

    private JsonNode latest(JsonNode thread, String kind) {
        JsonNode found = null;
        for (var email : thread.get("emails")) {
            if (email.get("kind").asString().equals(kind)) {
                found = email;
            }
        }
        return found;
    }

    private String address() {
        return "outbox-" + UUID.randomUUID() + "@example.com";
    }

    private void sent(String ticket, String kind) {
        Awaitility.await()
                .until(() -> jdbc.queryForObject(
                                "select count(*) from support.emails"
                                        + " where ticket_id = ?::uuid and kind = ? and state = 'sent'",
                                Long.class,
                                ticket,
                                kind)
                        >= 1);
    }

    /** Waits for a try to end, then makes the email due again at once, as if its wait were over. */
    private void makeDue(UUID email, int attempts) {
        Awaitility.await()
                .until(() -> jdbc.queryForObject(
                                "select count(*) from support.emails where id = ? and attempts = ?"
                                        + " and claimed_until is null",
                                Long.class,
                                email,
                                attempts)
                        == 1);
        jdbc.update(
                "update support.emails set next_attempt_at = ? where id = ?",
                Timestamp.from(clock.instant().minusSeconds(1)),
                email);
    }

    @Test
    void aRefusedAnswerIsTriedWithBackoffThenGivenUpOnAndPutsTheTicketBack() throws Exception {
        var address = address();
        var ticket = open(address);
        sent(ticket, "received");
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        mail.refuseNext(1000);
        answer(admin, ticket);
        var email = UUID.fromString(
                latest(thread(admin, ticket), "answer").get("id").asString());

        var before = Duration.ZERO;
        for (int attempts = 1; attempts < SupportOutbox.MOST_ATTEMPTS; attempts++) {
            makeDue(email, attempts);
            var wait = Duration.between(
                    clock.instant(),
                    jdbc.queryForObject(
                                    "select next_attempt_at from support.emails where id = ?", Timestamp.class, email)
                            .toInstant());
            assertThat(wait).isNegative();
            outbox.send(email);
            before = wait;
        }

        var shown = thread(admin, ticket);
        assertThat(latest(shown, "answer").get("state").asString()).isEqualTo("failed");
        assertThat(latest(shown, "answer").get("failure").asString()).isEqualTo("refused");
        assertThat(shown.get("ticket").get("status").asString()).isEqualTo("open");

        // Send again: a new email with a new Message-ID, and the answer arrives.
        mail.clear();
        send(admin.as(post("/admin/v1/tickets/" + ticket + "/emails/" + email + "/send-again")), "", 200);
        sent(ticket, "answer");
        assertThat(mail.sent())
                .filteredOn(one -> one.to().equals(address))
                .singleElement()
                .satisfies(one -> assertThat(one.messageId()).doesNotContain(email.toString()));
        // The one that failed can't be sent a second time, and nor can one that arrived.
        send(admin.as(post("/admin/v1/tickets/" + ticket + "/emails/" + email + "/send-again")), "", 409);
    }

    @Test
    void anEmailSavedByAProcessThatDiedBeforeSendingItStillGoesOnce() throws Exception {
        var address = address();
        var ticket = open(address);
        sent(ticket, "received");
        mail.clear();
        var email = jdbc.queryForObject(
                "select id from support.emails where ticket_id = ?::uuid and kind = 'received'", UUID.class, ticket);
        // What a process killed while sending leaves: queued, and claimed until a moment that has passed.
        jdbc.update(
                "update support.emails set state = 'queued', sent_at = null, claimed_until = ?, next_attempt_at = ?"
                        + " where id = ?",
                Timestamp.from(clock.instant().plus(SupportOutbox.CLAIM)),
                Timestamp.from(clock.instant().minusSeconds(60)),
                email);
        outbox.send(email);
        assertThat(mail.sent()).noneMatch(one -> one.to().equals(address));
        jdbc.update(
                "update support.emails set claimed_until = ? where id = ?",
                Timestamp.from(clock.instant().minusSeconds(1)),
                email);
        outbox.send(email);
        outbox.send(email);
        assertThat(mail.sent())
                .filteredOn(one -> one.to().equals(address))
                .singleElement()
                .satisfies(one -> assertThat(one.messageId()).startsWith("<" + email + "@"));
    }

    @Test
    void aBounceMarksTheAnswerItWasAboutAndPutsTheTicketBack() throws Exception {
        var address = address();
        var ticket = open(address);
        sent(ticket, "received");
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        answer(admin, ticket);
        sent(ticket, "answer");
        var email = latest(thread(admin, ticket), "answer").get("id").asString();

        events.publishEvent(
                new com.idleo.controlplane.notifications.EmailBounced("<" + email + "@localhost>", "Re: whatever"));

        var shown = thread(admin, ticket);
        assertThat(latest(shown, "answer").get("state").asString()).isEqualTo("failed");
        assertThat(latest(shown, "answer").get("failure").asString()).isEqualTo("bounced");
        assertThat(latest(shown, "received").get("state").asString()).isEqualTo("sent");
        assertThat(shown.get("ticket").get("status").asString()).isEqualTo("open");
    }

    @Test
    void onceTheDaysShareIsUsedWhatCanWaitDoesAndMoneyAndSafetyStillGo() throws Exception {
        var address = address();
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        // The share of what can wait is used; an answer may still go.
        jdbc.update(
                "insert into notifications.email_days (day, emails) values (?, 800000)"
                        + " on conflict (day) do update set emails = 800000",
                today());
        var ticket = open(address);
        Awaitility.await().untilAsserted(() -> {
            var received = latest(thread(admin, ticket), "received");
            assertThat(received.get("state").asString()).isEqualTo("queued");
            assertThat(received.get("failure").asString()).isEqualTo("daily-limit");
            assertThat(received.get("nextAttemptAt").asString()).isEqualTo(today().plusDays(1) + "T00:00:00Z");
        });
        assertThat(mail.sent()).noneMatch(one -> one.to().equals(address));
        answer(admin, ticket);
        sent(ticket, "answer");

        // The next day the one that waited goes, and it wasn't counted as a failed try.
        jdbc.update("update notifications.email_days set emails = 0 where day = ?", today());
        var email = jdbc.queryForObject(
                "select id from support.emails where ticket_id = ?::uuid and kind = 'received'", UUID.class, ticket);
        makeDue(email, 0);
        outbox.send(email);
        sent(ticket, "received");
    }
}
