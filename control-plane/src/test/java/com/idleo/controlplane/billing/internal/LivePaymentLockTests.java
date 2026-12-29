package com.idleo.controlplane.billing.internal;

import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.identity.AuditTrail;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/** Live Razorpay keys take no payment until every approval a payment needs is on record (ADR 0099). */
@ControlPlaneTest
@DirtiesContext
class LivePaymentLockTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    LiveApprovals approvals;

    /** A live key can't exist outside production, so the client is told it holds one. */
    @MockitoSpyBean
    RazorpayClient razorpay;

    @AfterEach
    void reset() {
        jdbc.update("delete from billing.live_money_approvals");
    }

    @Test
    void aLiveTopUpWaitsUntilRazorpayTheCaAndTheLawyerAreOnRecord() throws Exception {
        doReturn(true).when(razorpay).live();
        var renter = Buyers.renter(mvc, jdbc, Duration.ofDays(2));
        mvc.perform(post("/v1/wallet/topups")
                        .header("Authorization", renter.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amountPaise\":10000}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.type").value("/problems/payments-unavailable"));

        var id = UUID.randomUUID();
        var admin = new AuditTrail.Actor(AuditTrail.Actor.Kind.ADMIN, id, id.toString());
        for (var approval : LiveApprovals.Approval.values()) {
            if (approval.needs.contains(com.idleo.controlplane.billing.LiveMoney.Way.PAYMENTS)) {
                approvals.record(approval, "Letter 7", LocalDate.parse("2026-01-05"), "A. Rao", "received", admin);
            }
        }

        Buyers.order(mvc, renter, 10_000);
    }
}
