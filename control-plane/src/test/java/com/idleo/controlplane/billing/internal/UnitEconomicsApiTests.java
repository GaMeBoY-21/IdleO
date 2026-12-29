package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestRazorpayConfiguration;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionCharges;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The profit report over the real ledger (ADR 0100), and what an admin types for it. */
@ControlPlaneTest
class UnitEconomicsApiTests {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    ApplicationContext context;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    CreditReservations reservations;

    @Autowired
    SessionCharges charges;

    private void session(UUID renter, UUID host, long paise) {
        var session = UUID.randomUUID();
        transactions.executeWithoutResult(status -> reservations.reserve(renter, session, Paise.of(paise)));
        transactions.executeWithoutResult(status -> charges.settle(new SessionCharges.Charge(
                session,
                renter,
                UUID.randomUUID(),
                List.of(new SessionCharges.Part(host, Paise.of(paise))),
                Paise.of(0))));
    }

    private static JsonNode lineOf(JsonNode report, UUID host) {
        for (var line : report.get("byHost")) {
            if (line.get("key").asString().equals(host.toString())) {
                return line;
            }
        }
        throw new AssertionError("no line for " + host);
    }

    @Test
    void theReportTellsBoughtCreditFromFreeAndTypedCostsGiveTheHoursToCoverThem() throws Exception {
        var buyer = Buyers.renter(mvc, jdbc, Duration.ofDays(2));
        Buyers.buy(mvc, TestRazorpayConfiguration.RAZORPAY, buyer, 10_000);
        var gifted = Buyers.renter(mvc, jdbc, Duration.ofDays(2));
        TestCredit.grant(context, gifted.id(), 5_000);
        var bought = UUID.randomUUID();
        var free = UUID.randomUUID();
        session(buyer.id(), bought, 1_000);
        session(gifted.id(), free, 500);
        var admin = TestAdmins.signIn(mvc, jdbc, clock);

        var report = JsonMapper.builder()
                .build()
                .readTree(mvc.perform(admin.as(get("/admin/v1/unit-economics")))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());

        var paid = lineOf(report, bought);
        assertThat(paid.get("chargedPaise").asLong()).isEqualTo(1_000);
        assertThat(paid.get("renterPaidPaise").asLong()).isEqualTo(1_000);
        assertThat(paid.get("hostsPaise").asLong()).isEqualTo(800);
        assertThat(paid.get("paymentFeesPaise").asLong()).isPositive();
        assertThat(paid.get("leftPaise").asLong())
                .isEqualTo(200 - paid.get("paymentFeesPaise").asLong());
        var gift = lineOf(report, free);
        assertThat(gift.get("freeCreditPaise").asLong()).isEqualTo(500);
        assertThat(gift.get("renterPaidPaise").asLong()).isZero();
        assertThat(gift.get("leftPaise").asLong()).isEqualTo(-400);

        mvc.perform(admin.as(post("/admin/v1/unit-economics/prices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"price\":\"payout\",\"value\":700,\"note\":\"the invoice says so\"}")))
                .andExpect(status().isOk());
        mvc.perform(admin.as(post("/admin/v1/unit-economics/fixed-costs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"month\":\"2024-01\",\"item\":\"Server\",\"amountPaise\":730000,"
                                + "\"note\":\"the month's bill\"}")))
                .andExpect(status().isOk());
        var csv = mvc.perform(admin.as(get("/admin/v1/unit-economics/csv")))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(csv).startsWith("by,key,sessions,minutes,").contains("laptop," + bought + ",1,");
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.audit_log where action in ('costs.price', 'costs.fixed')",
                        Integer.class))
                .isGreaterThanOrEqualTo(2);
    }
}
