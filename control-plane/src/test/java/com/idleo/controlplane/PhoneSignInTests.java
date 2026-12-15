package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Phone sign-in end to end on the server (ADR 0068): an account from an SMS-proven number, and what's refused. */
@ControlPlaneTest
class PhoneSignInTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    private final TestIssuers issuers = TestIssuers.get();

    private static String number() {
        return "+919" + (100_000_000 + ThreadLocalRandom.current().nextInt(800_000_000));
    }

    private String phoneToken(String subject, String number) {
        return phoneToken(subject, number, clock.instant());
    }

    private String phoneToken(String subject, String number, Instant signedInAt) {
        return issuers.token(claims -> claims.subject(subject)
                .claim("auth_time", signedInAt.getEpochSecond())
                .claim("email", null)
                .claim("email_verified", null)
                .claim("phone_number", number)
                .claim(
                        "firebase",
                        Map.of("sign_in_provider", "phone", "identities", Map.of("phone", List.of(number)))));
    }

    @Test
    void aNumberTheProviderProvedMakesAnAccountWithNoEmail() throws Exception {
        var subject = UUID.randomUUID().toString();
        var number = number();

        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + phoneToken(subject, number)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.signInMethods[0]").value("phone"))
                .andExpect(jsonPath("$.signIn.phoneNumber").value(number))
                .andExpect(jsonPath("$.signIn.waysIn[0]").value("phone"));

        assertThat(jdbc.queryForObject(
                        "select u.phone_number from identity.users u join identity.external_identities e"
                                + " on e.user_id = u.id where e.subject = ?",
                        String.class,
                        subject))
                .isEqualTo(number);
    }

    @Test
    void aTokenFromAProviderWeDidntTurnOnIsRefusedAndMakesNothing() throws Exception {
        var subject = UUID.randomUUID().toString();
        var anonymous = issuers.token(claims -> claims.subject(subject)
                .claim("email", null)
                .claim("email_verified", null)
                .claim("firebase", Map.of("sign_in_provider", "anonymous")));

        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + anonymous))
                .andExpect(status().isUnauthorized());

        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.external_identities where subject = ?", Integer.class, subject))
                .isZero();
    }

    private org.springframework.test.web.servlet.ResultActions askForCode(String number, String device)
            throws Exception {
        return mvc.perform(post("/v1/public/phone-codes")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneNumber\":\"" + number + "\",\"device\":\"" + device + "\"}"));
    }

    @Test
    void askingForACodeAnswersTheSameWhetherOrNotTheNumberHasAnAccount() throws Exception {
        var known = number();
        mvc.perform(get("/v1/me")
                        .header(
                                "Authorization",
                                "Bearer " + phoneToken(UUID.randomUUID().toString(), known)))
                .andExpect(status().isOk());
        var unknown = number();

        var withAccount = askForCode(known, "device-" + UUID.randomUUID())
                .andExpect(status().isNoContent())
                .andReturn()
                .getResponse();
        var without = askForCode(unknown, "device-" + UUID.randomUUID())
                .andExpect(status().isNoContent())
                .andReturn()
                .getResponse();
        assertThat(withAccount.getContentAsString()).isEqualTo(without.getContentAsString());
        assertThat(withAccount.getHeaderNames()).isEqualTo(without.getHeaderNames());
    }

    @Test
    void aNumberIsLimitedAndOneInACountryThatIsntOpenIsRefused() throws Exception {
        var number = number();
        for (int ask = 0; ask < 3; ask++) {
            askForCode(number, "device-" + UUID.randomUUID()).andExpect(status().isNoContent());
        }
        askForCode(number, "device-" + UUID.randomUUID())
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.type").value("/problems/rate-limited"));

        askForCode("+14155550123", "device-" + UUID.randomUUID())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/country-not-open"));
        askForCode("98765 43210", "device-" + UUID.randomUUID()).andExpect(status().isBadRequest());
    }

    @Test
    void supportRefusingARecycledNumberEndsItsSignInsAndKeepsTheNumberOut() throws Exception {
        var subject = UUID.randomUUID().toString();
        var number = number();
        var phone = phoneToken(subject, number);
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + phone)).andExpect(status().isOk());
        var user = jdbc.queryForObject(
                "select user_id from identity.external_identities where subject = ?", UUID.class, subject);
        jdbc.update(
                "update identity.users set number_check = 'support', number_check_since = ? where id = ?",
                TestTime.sqlNow(),
                user);

        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        mvc.perform(admin.as(get("/admin/v1/number-checks").param("state", "support")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checks[?(@.userId == '" + user + "')].state")
                        .value("support"));
        mvc.perform(admin.as(post("/admin/v1/users/" + user + "/number-check/refuse"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"the caller couldn't say what the account was used for\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.numberCheck").value("refused"));

        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + phone)).andExpect(status().isUnauthorized());
        var ended = jdbc.queryForObject(
                        "select tokens_valid_after from identity.users where id = ?", Timestamp.class, user)
                .toInstant();
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + phoneToken(subject, number, ended)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/number-refused"));
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.audit_log where action = 'user.number_check_refused'"
                                + " and target_id = ?",
                        Integer.class,
                        user.toString()))
                .isEqualTo(1);
    }
}
