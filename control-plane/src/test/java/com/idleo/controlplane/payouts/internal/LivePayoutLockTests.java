package com.idleo.controlplane.payouts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.TestAdmins;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/** Live RazorpayX keys pay nobody until every approval a payout needs is on record (ADR 0099). */
@ControlPlaneTest
@DirtiesContext
class LivePayoutLockTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    MutableClock clock;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PayoutService payouts;

    @Autowired
    PayoutRequirement requirement;

    /** A live key can't exist outside production, so the client is told it holds one. */
    @MockitoSpyBean
    RazorpayXClient razorpayX;

    @AfterEach
    void reset() {
        jdbc.update("delete from billing.live_money_approvals");
        clock.reset();
    }

    private void record(TestAdmins.TestAdmin admin, String approval) throws Exception {
        mvc.perform(admin.as(post("/admin/v1/live-money/" + approval)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"document\":\"Letter " + approval + " 7\",\"documentDate\":\"2026-01-05\","
                                + "\"givenBy\":\"A. Rao\",\"reason\":\"received in writing\"}")))
                .andExpect(status().isOk());
    }

    @Test
    void aLivePayoutWaitsUntilRazorpayTheCaAndTheLawyerAreOnRecord() throws Exception {
        doReturn(true).when(razorpayX).live();
        var payees = new Payees(mvc, context);
        var owner = payees.earningAndVerified(1_000);
        clock.advance(Duration.ofDays(8));
        var admin = TestAdmins.signIn(mvc, jdbc, clock, Duration.ofDays(30));
        var payout = payouts.create(owner.id(), "weekly", null, Paise.of(100)).payout();

        payouts.send(payout.id());
        record(admin, "razorpayx-payouts");
        record(admin, "ca");
        payouts.send(payout.id());

        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("created");
        assertThat(requirement.missing(Flag.PAYOUTS_SEND))
                .hasValueSatisfying(why -> assertThat(why).contains("the lawyer's opinion"));
        mvc.perform(admin.as(get("/admin/v1/live-money")))
                .andExpect(jsonPath("$.payoutsReady").value(false))
                .andExpect(jsonPath("$.paymentsReady").value(false));

        record(admin, "lawyer");
        assertThat(requirement.missing(Flag.PAYOUTS_SEND)).isEmpty();
        payouts.send(payout.id());
        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("processing");

        // Withdrawn, it locks again at once; the record keeps both.
        mvc.perform(admin.as(post("/admin/v1/live-money/lawyer/withdraw")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"the opinion was superseded\"}")))
                .andExpect(jsonPath("$.payoutsReady").value(false));
        assertThat(jdbc.queryForObject("select count(*) from billing.live_money_approvals", Integer.class))
                .isEqualTo(4);
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.audit_log where action like 'live_money.%'", Integer.class))
                .isGreaterThanOrEqualTo(4);
    }
}
