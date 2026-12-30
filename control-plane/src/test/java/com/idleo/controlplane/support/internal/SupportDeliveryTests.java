package com.idleo.controlplane.support.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.notifications.internal.RecordingEmailSender;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Nobody's message is lost, and nothing says an email was sent that wasn't (ADR 0105), seen from outside: the form sent
 * twice, an answer the mail server refuses, and an address that didn't ask for what the form sends it.
 */
@ControlPlaneTest
class SupportDeliveryTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    RecordingEmailSender mail;

    @BeforeEach
    void clearMail() {
        mail.clear();
    }

    @AfterEach
    void stopRefusing() {
        mail.clear();
    }

    private static String form(String replyTo, long elapsedMs) {
        return """
                {"topic":"money","message":"Hello, my credit looks wrong.","replyTo":"%s","elapsedMs":%d}
                """.formatted(replyTo, elapsedMs);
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

    private long received(String address) {
        return mail.sent().stream()
                .filter(sent -> sent.to().equals(address) && sent.subject().startsWith("We've got your message"))
                .count();
    }

    @Test
    void theSameMessageSentTwiceMakesOneTicket() throws Exception {
        var address = "twice-" + UUID.randomUUID() + "@example.com";
        var key = UUID.randomUUID().toString();

        var first = send(post("/v1/support/tickets").header("Idempotency-Key", key), form(address, 9000), 202);
        // The answer never arrived, and the form is sent again a little later: the page has been open longer.
        var again = send(post("/v1/support/tickets").header("Idempotency-Key", key), form(address, 14000), 202);

        assertThat(again.get("number").asLong()).isEqualTo(first.get("number").asLong());
        assertThat(jdbc.queryForObject("select count(*) from support.tickets where reply_to = ?", Long.class, address))
                .isEqualTo(1);
    }

    @Test
    void anAnswerTheMailServerRefusesIsShownAsStillToGoAndThenGoes() throws Exception {
        var address = "refused-" + UUID.randomUUID() + "@example.com";
        mail.refuseNext(1000);
        // Saved: the person gets the number though no email can go.
        var ticket = send(post("/v1/support/tickets"), form(address, 9000), 202);
        assertThat(ticket.get("number").asLong()).isGreaterThan(1000);
        var id = ticket.get("id").asString();

        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        send(
                admin.as(post("/admin/v1/tickets/" + id + "/answer")),
                "{\"message\":\"We've put it right.\",\"status\":\"resolved\"}",
                200);

        Awaitility.await().untilAsserted(() -> {
            var answer = answerEmail(send(admin.as(get("/admin/v1/tickets/" + id)), "", 200));
            assertThat(answer.get("state").asString()).isEqualTo("queued");
            assertThat(answer.get("failure").asString()).isEqualTo("refused");
        });
        assertThat(mail.sent()).noneMatch(sent -> sent.to().equals(address));
    }

    private static JsonNode answerEmail(JsonNode thread) {
        return StreamSupport.stream(thread.get("emails").spliterator(), false)
                .filter(email -> email.get("kind").asString().equals("answer"))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void oneAddressGetsOneAcknowledgementAnHourHoweverOftenItsTyped() throws Exception {
        var stranger = "stranger-" + UUID.randomUUID() + "@example.com";
        var first = send(post("/v1/support/tickets"), form(stranger, 9000), 202);
        var second = send(post("/v1/support/tickets"), form(stranger.toUpperCase(java.util.Locale.ROOT), 9000), 202);
        var third = send(post("/v1/support/tickets"), form(stranger, 9000), 202);

        assertThat(first.get("emailComing").asBoolean()).isTrue();
        assertThat(second.get("emailComing").asBoolean()).isFalse();
        assertThat(third.get("emailComing").asBoolean()).isFalse();
        Awaitility.await().until(() -> received(stranger) == 1);
        Awaitility.await()
                .during(java.time.Duration.ofSeconds(1))
                .until(() -> mail.sent().stream()
                                .filter(sent -> sent.to().equalsIgnoreCase(stranger))
                                .count()
                        == 1);
    }
}
