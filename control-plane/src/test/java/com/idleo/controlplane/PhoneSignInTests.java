package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.identity.SignInAccounts;
import com.idleo.controlplane.identity.internal.ProviderAccountsProbe;
import com.idleo.controlplane.notifications.internal.RecordingEmailSender;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.awaitility.Awaitility;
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

    @Autowired
    SignInAccounts providers;

    @Autowired
    RecordingEmailSender emails;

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
        // The number comes off the account, here and at the provider, and every session there ends.
        assertThat(jdbc.queryForMap("select phone_number, ways_in::text from identity.users where id = ?", user))
                .containsEntry("phone_number", null)
                .containsEntry("ways_in", "{}");
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(ProviderAccountsProbe.lockdowns(providers))
                        .contains(subject + " keeps [], ends sessions"));
    }

    @Test
    void aRecycledNumbersCheckLocksTheAccountDownAndOnlyTheOwnersEmailLetsThemBackIn() throws Exception {
        var subject = UUID.randomUUID().toString();
        var number = number();
        var email = "owner-" + subject + "@example.com";
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + signIn(subject, "password", email, number)))
                .andExpect(status().isOk());
        var user = jdbc.queryForObject(
                "select user_id from identity.external_identities where subject = ?", UUID.class, subject);
        // Months unused, and then the number signs in: it may have a new owner.
        jdbc.update(
                "update identity.external_identities set last_sign_in_at = now() - interval '100 days',"
                        + " signed_in_at = now() - interval '100 days' where subject = ?",
                subject);
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + phoneToken(subject, number)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/number-check-required"));

        // The number comes off the account, here and at the provider, with everything linked there since it was last
        // used, and every session it has there ends: whoever holds the number can link nothing more.
        assertThat(jdbc.queryForMap(
                        "select phone_number, ways_in::text, number_check from identity.users where id = ?", user))
                .containsEntry("phone_number", null)
                .containsEntry("ways_in", "{email}")
                .containsEntry("number_check", "email");
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(ProviderAccountsProbe.lockdowns(providers))
                        .contains(subject + " keeps [password], ends sessions"));

        // A Google account linked in the moment before is refused, as every other way in is, and told the one way back.
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + signIn(subject, "google.com", email, number)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/number-check-required"))
                .andExpect(jsonPath("$.title").value("Continue with a code sent to your email"));

        // The code sent to the owner's own email, typed a moment later, lets them back in, and anything linked at the
        // provider since comes off. (A token says when it signed in only to the second, so the check is put a second
        // back: one from its own second would be earlier. Never the shared clock, which dates other tests'
        // certificates.)
        jdbc.update(
                "update identity.users set number_check_since = number_check_since - interval '1 second' where id = ?",
                user);
        new TestEmailCodes(mvc, emails).open(email);
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + byEmail(subject, email)))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForMap("select number_check, ways_in::text from identity.users where id = ?", user))
                .containsEntry("number_check", null)
                .containsEntry("ways_in", "{email}");
        Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() ->
                        assertThat(ProviderAccountsProbe.lockdowns(providers)).contains(subject + " keeps [password]"));
    }

    @Test
    void whileSupportChecksAnAccountAWayInLinkedSinceIsRefusedAndNothingIsFollowed() throws Exception {
        var subject = UUID.randomUUID().toString();
        var number = number();
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + phoneToken(subject, number)))
                .andExpect(status().isOk());
        var user = jdbc.queryForObject(
                "select user_id from identity.external_identities where subject = ?", UUID.class, subject);
        jdbc.update(
                "update identity.users set number_check = 'support', number_check_since = ? where id = ?",
                Timestamp.from(clock.instant().minusSeconds(3600)),
                user);

        // The number's new holder links their Google account at the provider and signs in with it.
        mvc.perform(get("/v1/me")
                        .header(
                                "Authorization",
                                "Bearer " + signIn(subject, "google.com", "g-" + subject + "@example.com", number)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/account-check-required"));
        // The number the account had still signs in, held for support, and nothing a token says is taken meanwhile.
        mvc.perform(get("/v1/me")
                        .header(
                                "Authorization",
                                "Bearer " + signIn(subject, "phone", "g-" + subject + "@example.com", number)))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForMap("select email, ways_in::text from identity.users where id = ?", user))
                .containsEntry("email", null)
                .containsEntry("ways_in", "{phone}");
    }

    @Test
    void onlyTheAccountsOwnEmailClearsTheCheckOnARecycledNumber() throws Exception {
        var subject = UUID.randomUUID().toString();
        var number = number();
        var email = "owner-" + subject + "@example.com";
        // The owner's account: their email and their number, both at the provider.
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + signIn(subject, "password", email, number)))
                .andExpect(status().isOk());
        var user = jdbc.queryForObject(
                "select user_id from identity.external_identities where subject = ?", UUID.class, subject);
        // The number went to someone new, who signed in with it after months of disuse: the account wants its email.
        jdbc.update(
                "update identity.users set number_check = 'email', number_check_since = ? where id = ?",
                Timestamp.from(clock.instant().minusSeconds(3600)),
                user);

        // They link a Google account of theirs at the provider (its SDK lets any signed-in person) and sign in with it.
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + signIn(subject, "google.com", email, number)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/number-check-required"));
        // Or they change the account's email at the provider to theirs, and sign in with a code sent to it.
        var theirs = "new-holder-" + subject + "@example.com";
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + signIn(subject, "password", theirs, number)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/number-check-required"));
        assertThat(jdbc.queryForMap("select email, number_check, ways_in::text from identity.users where id = ?", user))
                .as("nothing a token says is taken while the check waits")
                .containsEntry("email", email)
                .containsEntry("number_check", "email")
                .containsEntry("ways_in", "{email,phone}");

        // Or they set a password there while they hold the number's session, and sign in with it: the token says the
        // same
        // as an opened email's, the owner's own address and the provider's one name for both, and it isn't enough.
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + signIn(subject, "password", email, number)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/number-check-required"));

        // The owner signs in with the code sent to their own email: the check clears.
        new TestEmailCodes(mvc, emails).open(email);
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + signIn(subject, "password", email, number)))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select number_check from identity.users where id = ?", String.class, user))
                .isNull();
    }

    /** A sign-in by {@code email}, a code or a password alike, to the provider's account {@code subject}, which has no number any more. */
    private String byEmail(String subject, String email) {
        return issuers.token(claims -> claims.subject(subject)
                .claim("email", email)
                .claim("email_verified", true)
                .claim("phone_number", null)
                .claim(
                        "firebase",
                        Map.of("sign_in_provider", "password", "identities", Map.of("email", List.of(email)))));
    }

    /** A sign-in to the provider's account {@code subject}, which has a verified {@code email} and {@code number}. */
    private String signIn(String subject, String provider, String email, String number) {
        var identities = provider.equals("google.com")
                ? Map.of("google.com", List.of("g-" + subject), "email", List.of(email), "phone", List.of(number))
                : Map.of("email", List.of(email), "phone", List.of(number));
        return issuers.token(claims -> claims.subject(subject)
                .claim("email", email)
                .claim("email_verified", true)
                .claim("phone_number", number)
                .claim("firebase", Map.of("sign_in_provider", provider, "identities", identities)));
    }
}
