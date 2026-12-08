package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestRazorpayConfiguration;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.stripe.FakeStripe;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Stripe's payouts to our bank against the ledger (ADR 0055, ADR 0066): what a payout carried matches what we booked, in the
 * currency it was paid in, and leaves nothing of it in clearing; Stripe's own conversion goes through fx_clearing at Stripe's
 * rate; a payout the bank sends back leaves the bank again until it's settled; and what nobody can explain is a person's to.
 */
@ControlPlaneTest
class StripeSettlementsTests {

    private static final FakeStripe STRIPE = TestRazorpayConfiguration.STRIPE;

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    BankSettlements settlements;

    @Autowired
    CreditRefunds refunds;

    @BeforeEach
    void openTheUs() {
        TestExchangeRates.keep(context);
        STRIPE.clock = clock;
        StripeBuyers.open(jdbc);
    }

    @AfterEach
    void closeTheUs() {
        StripeBuyers.close(jdbc);
        clock.reset();
    }

    private String paid() throws Exception {
        return StripeBuyers.paid(mvc, StripeBuyers.order(mvc, StripeBuyers.american(mvc, jdbc)));
    }

    private void fetch() {
        assertThat(settlements
                        .fetch(LocalDate.ofInstant(clock.instant(), Periods.INDIA))
                        .unread())
                .isEmpty();
    }

    private String state(String settlement) {
        return jdbc.queryForObject("select state from billing.settlements where id = ?", String.class, settlement);
    }

    private Map<String, Object> item(String entity) {
        return jdbc.queryForMap(
                "select match, state, our_paise, resolution from billing.settlement_items where entity_id = ?"
                        + " order by settlement_id nulls last limit 1",
                entity);
    }

    /** A settlement's transactions, each account's debits less credits, by currency. */
    private Map<String, Long> booked(String settlement) {
        var sums = new TreeMap<String, Long>();
        jdbc.query(
                "select e.account, e.currency, sum(case e.direction when 'debit' then e.amount_paise else -e.amount_paise end)"
                        + " from billing.ledger_entries e join billing.settlements s"
                        + " on e.txn_id in (s.txn_id, s.returned_txn_id) where s.id = ? group by 1, 2",
                rs -> {
                    if (rs.getLong(3) != 0) {
                        sums.put(rs.getString(1) + " " + rs.getString(2), rs.getLong(3));
                    }
                },
                settlement);
        return sums;
    }

    private void everyCheckPasses(String settlement) {
        assertThat(jdbc.queryForList(
                        "select check_number from billing.ledger_check_findings() where check_number in (1, 2, 18, 19, 20, 21)",
                        Integer.class))
                .as(settlement)
                .isEmpty();
    }

    @Test
    void aPayoutLeavesNothingOfWhatItCarriedInClearingAndIsBookedOnce() throws Exception {
        var payment = paid();
        var renter = jdbc.queryForObject(
                "select user_id from billing.topups where payment_id = ?", java.util.UUID.class, payment);
        var asked = refunds.request(renter, Money.of(500, "USD"), null);
        refunds.approve(asked.id(), Money.of(500, "USD"), "asked for it back", AuditTrail.Actor.system("test"));
        var settlement = STRIPE.settle("usd");
        STRIPE.carryPayment(settlement, payment, 1080, 61);
        STRIPE.carryRefunds(settlement, payment, 540);
        STRIPE.carryFee(settlement, 25);
        fetch();
        assertThat(booked(settlement)).as("on its way").isEmpty();

        STRIPE.arrive(settlement, "paid");
        fetch();
        fetch();
        assertThat(state(settlement)).isEqualTo("matched");
        assertThat(item(payment)).containsEntry("match", "matched").containsEntry("our_paise", 1080L);
        // $10.80 came in and $5.40 went back: what's left of them is out of clearing, less what Stripe kept.
        assertThat(booked(settlement))
                .isEqualTo(Map.of("bank USD", 454L, "gateway_fees USD", 86L, "gateway_clearing USD", -540L));
        everyCheckPasses(settlement);
    }

    @Test
    void whatStripeConvertedLeavesClearingInTheCurrencyItWasPaidIn() throws Exception {
        var kept = paid();
        var disputed = paid();
        var dispute = STRIPE.dispute("du_" + disputed, disputed, "needs_response", true);
        StripeBuyers.send(mvc, "charge.dispute.created", dispute);
        var settlement = STRIPE.settle("eur");
        STRIPE.carryPayment(settlement, kept, 1000, 45);
        STRIPE.carryPayment(settlement, disputed, 998, 45);
        STRIPE.carryDispute(settlement, dispute, -1003, 1500);
        STRIPE.arrive(settlement, "paid");
        fetch();
        assertThat(state(settlement)).isEqualTo("matched");
        // Two payments of $10.80, one of them taken back: $10.80 net, for which Stripe gave €9.95, before its fees.
        assertThat(booked(settlement))
                .isEqualTo(Map.of(
                        "bank EUR", -595L,
                        "gateway_fees EUR", 1590L,
                        "fx_clearing EUR", -995L,
                        "fx_clearing USD", 1080L,
                        "gateway_clearing USD", -1080L));
        everyCheckPasses(settlement);
    }

    @Test
    void aPayoutTheBankSendsBackLeavesTheBankUntilItsSettledAgain() throws Exception {
        var payment = paid();
        var first = STRIPE.settle("usd");
        STRIPE.carryPayment(first, payment, 1080, 61);
        STRIPE.arrive(first, "paid");
        fetch();
        assertThat(booked(first)).containsEntry("bank USD", 1019L);

        clock.advance(Duration.ofDays(2));
        STRIPE.arrive(first, "failed");
        fetch();
        assertThat(booked(first)).isEqualTo(Map.of("gateway_fees USD", 61L, "gateway_clearing USD", -61L));

        var second = STRIPE.settle("usd");
        STRIPE.carryReturned(second, first);
        STRIPE.arrive(second, "paid");
        fetch();
        assertThat(state(second)).isEqualTo("matched");
        assertThat(booked(second)).isEqualTo(Map.of("bank USD", 1019L, "gateway_clearing USD", -1019L));
        everyCheckPasses(second);
    }

    @Test
    void whatNobodyCanExplainIsAPersonsAndAPaymentNoPayoutCarriedIsMissingUntilOneDoes() throws Exception {
        var payment = paid();
        clock.advance(Duration.ofDays(4));
        var byHand = STRIPE.settle("usd");
        STRIPE.byHand(byHand, 700);
        fetch();
        assertThat(state(byHand)).isEqualTo("unmatched");
        assertThat(item(byHand)).containsEntry("match", "missing_ours").containsEntry("state", "open");
        assertThat(booked(byHand)).isEqualTo(Map.of("bank USD", 700L, "gateway_clearing USD", -700L));
        assertThat(item(payment)).containsEntry("match", "missing_theirs").containsEntry("state", "open");
        assertThat(context.getBean(SettlementWorkQueue.class).open())
                .filteredOn(
                        work -> work.title().contains(byHand) || work.title().contains(payment))
                .hasSize(2)
                .allSatisfy(work -> assertThat(work.currency()).isEqualTo("USD"));

        // Carried at last, with twice the fee we'd expect.
        var late = STRIPE.settle("usd");
        STRIPE.carryPayment(late, payment, 1080, 400);
        STRIPE.arrive(late, "paid");
        fetch();
        assertThat(item(payment)).containsEntry("match", "unexpected_fee").containsEntry("state", "open");
        assertThat(jdbc.queryForObject(
                        "select resolution from billing.settlement_items where entity_id = ? and settlement_id is null",
                        String.class,
                        payment))
                .isEqualTo("settled_later");
    }
}
