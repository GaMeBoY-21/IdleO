package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestUsers;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Signing out everywhere (ADR 0062): a stolen ID token, or one refreshed from a stolen sign-in, stops working at once,
 * by the person's own hand or an admin's; signing in again comes back in.
 */
@ControlPlaneTest
class SignOutEverywhereTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private record Person(String subject, String email) {

        static Person someone() {
            var id = UUID.randomUUID();
            return new Person("signout-" + id, "signout-" + id + "@example.com");
        }

        /** A token from a sign-in at {@code signedIn}, issued now: a fresh one, or one refreshed since. */
        String token(Instant signedIn) {
            return TestUsers.bearer(subject, email, signedIn, Duration.ofHours(1));
        }
    }

    private MockHttpServletResponse me(String bearer) throws Exception {
        return mvc.perform(get("/v1/me").header("Authorization", bearer))
                .andReturn()
                .getResponse();
    }

    @Test
    void aPersonSigningOutEverywhereEndsEveryEarlierSignInEvenRefreshedOnes() throws Exception {
        var person = Person.someone();
        var signedIn = clock.instant().minus(Duration.ofMinutes(20));
        var stolen = person.token(signedIn);
        var theirs = person.token(signedIn);
        assertThat(me(stolen).getStatus()).isEqualTo(200);

        assertThat(mvc.perform(post("/v1/me/sign-out-everywhere").header("Authorization", theirs))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(204);

        var refused = me(stolen);
        assertThat(refused.getStatus()).isEqualTo(401);
        assertThat(refused.getContentAsString()).contains("/problems/unauthenticated");
        assertThat(me(person.token(signedIn)).getStatus())
                .as("refreshed from the same sign-in: still that sign-in")
                .isEqualTo(401);
        assertThat(me(person.token(clock.instant().plusSeconds(2))).getStatus())
                .as("signed in again")
                .isEqualTo(200);
    }

    @Test
    void anAdminSignsATakenOverAccountOutEverywhereWithAReason() throws Exception {
        var person = Person.someone();
        var stolen = person.token(clock.instant().minus(Duration.ofMinutes(5)));
        assertThat(me(stolen).getStatus()).isEqualTo(200);
        var userId = jdbc.queryForObject(
                "select user_id from identity.external_identities where subject = ?", UUID.class, person.subject());
        var admin = TestAdmins.signIn(mvc, jdbc, clock);

        var answered = mvc.perform(admin.as(post("/admin/v1/users/" + userId + "/sign-out-everywhere"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"the owner wrote in: their laptop was stolen\"}"))
                .andReturn()
                .getResponse();
        assertThat(answered.getStatus()).as(answered.getContentAsString()).isEqualTo(200);

        assertThat(me(stolen).getStatus()).isEqualTo(401);
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.audit_log where action = 'user.sign_out_everywhere'"
                                + " and target_id = ?",
                        Integer.class,
                        userId.toString()))
                .isOne();
        assertThat(me(person.token(clock.instant().plusSeconds(2))).getStatus()).isEqualTo(200);
    }

    @Test
    void aKeyCantSignItsOwnerOut() throws Exception {
        var user = TestUsers.signUp(mvc);
        var key = tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .readTree(mvc.perform(post("/v1/api-keys")
                                .header("Authorization", user.bearer())
                                .header("Idempotency-Key", UUID.randomUUID().toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"laptop\",\"scope\":\"full\"}"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("key")
                .asString();

        var refused = mvc.perform(post("/v1/me/sign-out-everywhere").header("Authorization", "Bearer " + key))
                .andReturn()
                .getResponse();
        assertThat(refused.getStatus()).isEqualTo(403);
        assertThat(refused.getContentAsString()).contains("/problems/browser-sign-in-required");
        assertThat(me(user.bearer()).getStatus()).isEqualTo(200);
    }
}
