package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Usernames end to end (ADR 0077): one per account, never shared, never reused, and nothing opens without one. */
@ControlPlaneTest
class UsernameTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @AfterEach
    void putTheClockBack() {
        clock.reset();
    }

    private ResultActions choose(String bearer, String name) throws Exception {
        return mvc.perform(put("/v1/me/username")
                .header("Authorization", bearer)
                .header("Idempotency-Key", "\"" + UUID.randomUUID() + "\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\"}".formatted(name)));
    }

    private ResultActions availability(String bearer, String name) throws Exception {
        return mvc.perform(get("/v1/usernames/{name}/availability", name).header("Authorization", bearer));
    }

    @Test
    void twoPeopleRacingForOneNameExactlyOneWinsAndTheOtherIsToldItsTaken() throws Exception {
        var name = TestUsers.freshUsername();
        var racers = new java.util.ArrayList<TestUsers.TestUser>();
        for (int i = 0; i < 8; i++) {
            racers.add(TestUsers.signUpWithoutUsername(mvc));
        }

        var outcomes = Races.atOnce(
                racers.size(),
                n -> choose(racers.get(n).bearer(), name).andReturn().getResponse());

        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome.thrown()).isNull());
        var statuses =
                outcomes.stream().map(outcome -> outcome.value().getStatus()).toList();
        assertThat(statuses).containsOnly(200, 409);
        assertThat(statuses.stream().filter(code -> code == 200)).hasSize(1);
        outcomes.stream().filter(outcome -> outcome.value().getStatus() == 409).forEach(outcome -> {
            try {
                assertThat(outcome.value().getContentAsString()).contains("/problems/username-taken");
            } catch (java.io.UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        });
        assertThat(jdbc.queryForObject("select count(*) from identity.users where username = ?", Integer.class, name))
                .isEqualTo(1);
    }

    @Test
    void anAccountWithoutAUsernameIsSentToChooseOneAndRefusedElseUntilItDoes() throws Exception {
        var person = TestUsers.signUpWithoutUsername(mvc);

        mvc.perform(get("/v1/me").header("Authorization", person.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/v1/sessions").header("Authorization", person.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/username-required"));
        mvc.perform(get("/v1/wallet").header("Authorization", person.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/username-required"));

        var name = TestUsers.freshUsername();
        choose(person.bearer(), name.toUpperCase(java.util.Locale.ROOT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(name));

        mvc.perform(get("/v1/me").header("Authorization", person.bearer()))
                .andExpect(jsonPath("$.username").value(name));
        mvc.perform(get("/v1/sessions").header("Authorization", person.bearer()))
                .andExpect(status().isOk());
    }

    @Test
    void aHeldAccountWithoutAUsernameCanStillReadItsStandingAndAppeal() throws Exception {
        var person = TestUsers.signUpWithoutUsername(mvc);
        jdbc.update("update identity.users set status = 'suspended' where id = ?", person.id());

        // What's open to a held account doesn't wait on a name it may never get to choose.
        mvc.perform(get("/v1/me/enforcements").header("Authorization", person.bearer()))
                .andExpect(status().isOk());
        mvc.perform(get("/v1/wallet").header("Authorization", person.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/account-suspended"));
    }

    @Test
    void namesAreUniqueWhateverTheirCase() throws Exception {
        var first = TestUsers.signUpWithoutUsername(mvc);
        var second = TestUsers.signUpWithoutUsername(mvc);
        var name = TestUsers.freshUsername();

        choose(first.bearer(), name).andExpect(status().isOk());

        availability(second.bearer(), name.toUpperCase(java.util.Locale.ROOT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("taken"))
                .andExpect(jsonPath("$.suggestions.length()").value(3));
        availability(first.bearer(), name).andExpect(jsonPath("$.status").value("yours"));
        choose(second.bearer(), " " + name.toUpperCase(java.util.Locale.ROOT) + " ")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/username-taken"))
                .andExpect(jsonPath("$.suggestions.length()").value(3));
    }

    @Test
    void theCheckAnswersReservedAndInvalidAndAvailable() throws Exception {
        var person = TestUsers.signUp(mvc);

        availability(person.bearer(), "support").andExpect(jsonPath("$.status").value("reserved"));
        availability(person.bearer(), "ravi__k")
                .andExpect(jsonPath("$.status").value("invalid"))
                .andExpect(jsonPath("$.detail").isNotEmpty());
        availability(person.bearer(), "ravi9876543210")
                .andExpect(jsonPath("$.status").value("invalid"));
        availability(person.bearer(), TestUsers.freshUsername())
                .andExpect(jsonPath("$.status").value("available"));

        choose(person.bearer(), "admin").andExpect(jsonPath("$.type").value("/problems/username-reserved"));
        choose(person.bearer(), "ravi_whatsapp").andExpect(jsonPath("$.type").value("/problems/username-invalid"));
    }

    @Test
    void aChangeNeedsAFreshSignInAndWaitsThirtyDaysAndTheOldNameIsNeverGivenAgain() throws Exception {
        var subject = UUID.randomUUID().toString();
        var email = subject + "@example.com";
        var person = TestUsers.signUpAs(mvc, subject, email, Duration.ofDays(90));
        // Signing up chose the first name, as the "Choose a username" step does.
        var first = jdbc.queryForObject("select username from identity.users where id = ?", String.class, person.id());
        var second = TestUsers.freshUsername();
        // Signed up before the clock moves: a new sign-in's token is stamped with the real time.
        var someoneElse = TestUsers.signUpLasting(mvc, Duration.ofDays(90));

        var fresh = TestUsers.bearer(subject, email, clock.instant(), Duration.ofDays(90));
        choose(fresh, second)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/username-change-too-soon"))
                .andExpect(jsonPath("$.changeableFrom").isNotEmpty());

        clock.advance(Duration.ofDays(31));
        var stale = TestUsers.bearer(subject, email, clock.instant().minus(Duration.ofHours(1)), Duration.ofDays(90));
        choose(stale, second).andExpect(jsonPath("$.type").value("/problems/fresh-sign-in-required"));

        fresh = TestUsers.bearer(subject, email, clock.instant(), Duration.ofDays(90));
        choose(fresh, second)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changeableFrom").isNotEmpty());

        // The name it left is retired for good: nobody else can have it.
        availability(someoneElse.bearer(), first).andExpect(jsonPath("$.status").value("taken"));
        assertThat(jdbc.queryForObject(
                        "select released_because from identity.usernames where name = ?", String.class, first))
                .isEqualTo("renamed");
    }

    @Test
    void choosingTheSameNameTwiceWithOneKeyIsOneChoice() throws Exception {
        var person = TestUsers.signUpWithoutUsername(mvc);
        var key = "\"" + UUID.randomUUID() + "\"";
        var name = TestUsers.freshUsername();
        for (int i = 0; i < 2; i++) {
            mvc.perform(put("/v1/me/username")
                            .header("Authorization", person.bearer())
                            .header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"username\":\"%s\"}".formatted(name)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.username").value(name));
        }
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.security_events where user_id = ? and kind = 'username_chosen'",
                        Integer.class,
                        person.id()))
                .isEqualTo(1);
    }

    @Test
    void trustAndSafetyResetsANameWhichIsRetiredAndThePersonChoosesAgain() throws Exception {
        var person = TestUsers.signUpWithoutUsername(mvc);
        var abusive = TestUsers.freshUsername();
        choose(person.bearer(), abusive).andExpect(status().isOk());
        var admin = TestAdmins.signInAs(mvc, jdbc, clock, "trust_safety");

        mvc.perform(admin.as(post("/admin/v1/users/{id}/usernames/reset", person.id()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Pretends to be a well-known host.\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.names[0].name").value(abusive))
                .andExpect(jsonPath("$.names[0].releasedBecause").value("renamed_by_admin"));
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.audit_log where action = 'user.username_reset' and target_id = ?",
                        Integer.class,
                        person.id().toString()))
                .isEqualTo(1);

        mvc.perform(get("/v1/sessions").header("Authorization", person.bearer()))
                .andExpect(jsonPath("$.type").value("/problems/username-required"));
        // A new one right away: the reset isn't the person's change, so the 30 days don't apply.
        choose(person.bearer(), TestUsers.freshUsername()).andExpect(status().isOk());
        var other = TestUsers.signUpWithoutUsername(mvc);
        choose(other.bearer(), abusive).andExpect(status().isConflict());

        mvc.perform(admin.as(get("/admin/v1/users").param("query", "@" + abusive)))
                .andExpect(jsonPath("$.users[0].id").value(person.id().toString()));
    }
}
