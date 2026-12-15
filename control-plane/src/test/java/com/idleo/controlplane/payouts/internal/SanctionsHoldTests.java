package com.idleo.controlplane.payouts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.SanctionsScreening;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** A host whose name is on a sanctions list (ADR 0066): paid only once an admin says it's someone else, and never banned. */
@ControlPlaneTest
class SanctionsHoldTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    PayoutService payouts;

    @Autowired
    SanctionsScreening sanctions;

    @AfterEach
    void now() {
        clock.reset();
    }

    @Test
    void aMatchHoldsThePayoutForAnAdminAndClearingItPaysThem() throws Exception {
        var owner = new Payees(mvc, context).earningAndVerified(1_000);
        clock.advance(PayoutsTests.PAST_WINDOW);
        jdbc.update(
                "insert into markets.sanctions_imports (list, entries, sha256, imported_at)"
                        + " values ('un', 1, repeat('0', 64), ?) on conflict (list) do nothing",
                TestTime.sqlNow());
        jdbc.update(
                "insert into markets.sanctions_names (list, entry_ref, name, key, kind)"
                        + " values ('un', 'XXi.777', 'SHARED, Very Much', 'much shared very', 'person') on conflict do nothing");

        sanctions.screen(owner.id(), "Very Much Shared");
        sanctions.screen(owner.id(), "Very Much Shared");

        var held = payouts.create(owner.id(), "weekly", null, Paise.of(100));
        assertThat(held.payout()).isNull();
        assertThat(held.notPaid()).isEqualTo(PayoutService.NotPaid.SANCTIONS_REVIEW);
        assertThat(jdbc.queryForObject("select status from identity.users where id = ?", String.class, owner.id()))
                .as("nobody is suspended for a name")
                .isEqualTo("active");

        var admin = TestAdmins.signIn(mvc, jdbc, clock, Payees.LIFETIME);
        mvc.perform(admin.as(get("/admin/v1/sanctions-matches")
                        .param("user", owner.id().toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matches.length()").value(1))
                .andExpect(jsonPath("$.matches[0].state").value("open"));
        var match = jdbc.queryForObject(
                "select id::text from markets.sanctions_matches where user_id = ?", String.class, owner.id());
        mvc.perform(admin.as(post("/admin/v1/sanctions-matches/" + match + "/clear"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"another person: the birth year differs\"}"))
                .andExpect(status().isOk());
        sanctions.screen(owner.id(), "Very Much Shared");

        assertThat(payouts.create(owner.id(), "weekly", null, Paise.of(100)).payout())
                .as("cleared, and the same entry isn't raised again")
                .isNotNull();
    }
}
