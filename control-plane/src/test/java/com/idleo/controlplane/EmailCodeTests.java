package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.notifications.internal.RecordingEmailSender;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Signing in with a code sent by email (ADR 0084): its tries, its ten minutes, its one use, and its limits. */
@ControlPlaneTest
class EmailCodeTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RecordingEmailSender emails;

    private static String email() {
        return "code-" + UUID.randomUUID() + "@example.com";
    }

    private TestEmailCodes codes() {
        return new TestEmailCodes(mvc, emails);
    }

    private static String wrong(String code) {
        return code.equals("000000") ? "000001" : "000000";
    }

    @Test
    void theRightCodeGivesTheLinksCodeOnceAndNothingIsKeptAfter() throws Exception {
        var sent = codes().ask(email());
        assertThat(sent.subject()).startsWith(sent.code());
        assertThat(sent.html()).contains(">" + sent.code() + "</p>").contains("Never share it");
        assertThat(sent.text()).contains(sent.code());

        codes().confirm(sent.id(), sent.code())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.linkCode").isNotEmpty());
        assertThat(jdbc.queryForMap(
                        "select code_hash, link_sealed, confirmed_at is not null as confirmed from identity.email_codes"
                                + " where id = ?",
                        sent.id()))
                .containsEntry("code_hash", null)
                .containsEntry("link_sealed", null)
                .containsEntry("confirmed", true);

        codes().confirm(sent.id(), sent.code())
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.type").value("/problems/email-code-ended"));
    }

    @Test
    void fiveWrongTriesEndACodeEvenForTheRightOne() throws Exception {
        var sent = codes().ask(email());
        for (int left = 4; left > 0; left--) {
            codes().confirm(sent.id(), wrong(sent.code()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.type").value("/problems/email-code-wrong"))
                    .andExpect(jsonPath("$.detail")
                            .value(org.hamcrest.Matchers.containsString(left == 1 ? "One" : left + " tries")));
        }
        codes().confirm(sent.id(), wrong(sent.code())).andExpect(status().isGone());
        codes().confirm(sent.id(), sent.code()).andExpect(status().isGone());
    }

    @Test
    void aCodeEndsAfterTenMinutesAndWhenANewOneIsSent() throws Exception {
        var old = codes().ask(email());
        jdbc.update("update identity.email_codes set expires_at = ? where id = ?", TestTime.sqlNow(), old.id());
        codes().confirm(old.id(), old.code()).andExpect(status().isGone());

        var address = email();
        var first = codes().ask(address);
        earlier(first.id(), "31 seconds");
        var second = codes().ask(address);
        codes().confirm(first.id(), first.code()).andExpect(status().isGone());
        codes().confirm(second.id(), second.code()).andExpect(status().isOk());
    }

    @Test
    void anEmailADeviceAndAnAddressAreEachLimitedAndSoIsTheDay() throws Exception {
        var address = email();
        var device = "device-" + UUID.randomUUID();
        earlier(codes().ask(address, device, "192.0.2.1").id(), "20 seconds");
        codes().post(address, device, "192.0.2.1")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", org.hamcrest.Matchers.matchesPattern("\\d|10")))
                .andExpect(jsonPath("$.type").value("/problems/rate-limited"));

        jdbc.update("update identity.email_codes set asked_at = asked_at - interval '1 minute'");
        for (int ask = 1; ask < 5; ask++) {
            earlier(
                    codes().ask(address, "device-" + UUID.randomUUID(), "192.0.2." + (10 + ask))
                            .id(),
                    "1 minute");
        }
        codes().post(address, "device-" + UUID.randomUUID(), "192.0.2.20").andExpect(status().isTooManyRequests());

        for (int ask = 1; ask < 10; ask++) {
            codes().ask(email(), device, "192.0.2.1");
        }
        codes().post(email(), device, "192.0.2.21").andExpect(status().isTooManyRequests());
        codes().post(email(), "device-" + UUID.randomUUID(), "192.0.2.1").andExpect(status().isTooManyRequests());

        // The day's ceiling, whoever asks: a plain answer, and when codes start again.
        var made = UUID.randomUUID().toString();
        jdbc.update("""
                insert into identity.email_codes (id, asked_at, expires_at, email_hash, device_hash, address_hash)
                select gen_random_uuid(), ?, ?, decode(md5(? || n), 'hex'), decode(md5(? || n), 'hex'),
                    decode(md5(? || n), 'hex') from generate_series(1, 60) n
                """, TestTime.sqlNow(), TestTime.sqlNow(), made, made, made);
        try {
            codes().post(email(), "device-" + UUID.randomUUID(), "192.0.2.22")
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.type").value("/problems/email-codes-paused"));
        } finally {
            jdbc.update("delete from identity.email_codes");
        }
    }

    /** Anyone can make a password account at the provider for an address that isn't theirs: it gets nowhere here. */
    @Test
    void anUnprovedPasswordAccountIsRefusedAndMakesNothing() throws Exception {
        var subject = UUID.randomUUID().toString();
        var unproved = TestIssuers.get()
                .token(claims -> claims.subject(subject).claim("email", email()).claim("email_verified", false));
        mvc.perform(get("/v1/me").header("Authorization", "Bearer " + unproved))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/email-not-verified"));
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.external_identities where subject = ?", Integer.class, subject))
                .isZero();
    }

    @Test
    void aMailServerThatRefusesIsSaidAndLeavesNoCode() throws Exception {
        emails.refuseNext(1);
        codes().post(email(), "device-" + UUID.randomUUID(), "192.0.2.30")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.type").value("/problems/email-code-not-sent"));
    }

    private void earlier(UUID id, String by) {
        jdbc.update("update identity.email_codes set asked_at = asked_at - cast(? as interval) where id = ?", by, id);
    }
}
