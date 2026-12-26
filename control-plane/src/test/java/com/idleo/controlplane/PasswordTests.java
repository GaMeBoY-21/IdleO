package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.identity.SignInAccounts;
import com.idleo.controlplane.identity.internal.ProviderAccountsProbe;
import com.idleo.controlplane.notifications.internal.RecordingEmailSender;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** The account's password (ADR 0084): chosen, changed and removed, each ending the other sign-ins. */
@ControlPlaneTest
class PasswordTests {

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

    private static String token(String subject, Instant signedInAt) {
        return TestIssuers.get()
                .token(claims -> claims.subject(subject)
                        .claim("email", "owner-" + subject + "@example.com")
                        .claim("auth_time", signedInAt.getEpochSecond()));
    }

    @Test
    void aPasswordIsPartOfSigningUpAndRemovingItEndsTheOthersAndTakesItOffAtTheProvider() throws Exception {
        var subject = UUID.randomUUID().toString();
        var now = clock.instant();
        var here = "Bearer " + token(subject, now);
        var elsewhere = "Bearer " + token(subject, now.minusSeconds(300));
        mvc.perform(get("/v1/me").header("Authorization", elsewhere))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signIn.password").value(false));

        // Signing up: nobody is told of what they are doing, and the other tab carries on.
        mvc.perform(put("/v1/me/password").header("Authorization", here)).andExpect(status().isNoContent());
        mvc.perform(get("/v1/me").header("Authorization", elsewhere))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signIn.password").value(true));

        mvc.perform(delete("/v1/me/password").header("Authorization", here)).andExpect(status().isNoContent());
        mvc.perform(get("/v1/me").header("Authorization", elsewhere)).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/me").header("Authorization", here))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signIn.password").value(false));
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(ProviderAccountsProbe.lockdowns(providers))
                    .contains(subject + " keeps [google.com, password, phone]");
            assertThat(emails.sent())
                    .anyMatch(sent -> sent.to().equals("owner-" + subject + "@example.com")
                            && sent.text().contains("Your password was removed"));
        });
    }

    @Test
    void changingItNeedsAFreshSignIn() throws Exception {
        var stale =
                "Bearer " + token(UUID.randomUUID().toString(), clock.instant().minus(Duration.ofMinutes(11)));
        mvc.perform(get("/v1/me").header("Authorization", stale)).andExpect(status().isOk());
        for (var change : java.util.List.of(put("/v1/me/password"), delete("/v1/me/password"))) {
            mvc.perform(change.header("Authorization", stale))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.type").value("/problems/fresh-sign-in-required"));
        }
    }
}
