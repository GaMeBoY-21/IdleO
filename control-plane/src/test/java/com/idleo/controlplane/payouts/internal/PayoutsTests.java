package com.idleo.controlplane.payouts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.Races;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestRazorpayConfiguration;
import com.idleo.controlplane.billing.HostPayouts;
import com.idleo.controlplane.billing.PayoutHolds;
import com.idleo.controlplane.razorpay.FakeRazorpayX;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Paying hosts (ADR 0040), against the fake RazorpayX: earnings wait out the dispute window and any open report, a
 * payout moves the money into flight before RazorpayX is asked, and every outcome RazorpayX can give puts the money
 * where it belongs, once, however often and in whatever order its events come.
 */
@ControlPlaneTest
class PayoutsTests {

    static final FakeRazorpayX RAZORPAYX = TestRazorpayConfiguration.RAZORPAYX;
    static final Duration PAST_WINDOW = Duration.ofDays(7).plusMinutes(5);

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    MutableClock clock;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    HostPayouts ledger;

    @Autowired
    PayoutService payouts;

    @Autowired
    PayoutRuns runs;

    @Autowired
    PayoutHolds holds;

    @Autowired
    PlatformTransactionManager transactionManager;

    Payees payees;

    @BeforeEach
    void setUp() {
        payees = new Payees(mvc, context);
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private long balance(String account, UUID owner) {
        return Payees.balance(jdbc, account, owner);
    }

    private PayoutService.Payout paid(Payees.Owner owner) {
        var outcome = payouts.create(owner.id(), "weekly", null, Paise.of(100));
        assertThat(outcome.notPaid()).isNull();
        payouts.send(outcome.payout().id());
        return payouts.find(outcome.payout().id()).orElseThrow();
    }

    @Test
    void earningsArePendingForTheDisputeWindowThenAvailable() throws Exception {
        var owner = payees.owner();
        payees.earn(owner.hostId(), 1_000);

        var during = ledger.position(owner.id());
        assertThat(during.pendingPaise()).isEqualTo(800);
        assertThat(during.availablePaise()).isZero();
        assertThat(during.pending()).singleElement().satisfies(session -> {
            assertThat(session.availableAt())
                    .isBetween(
                            clock.instant().plus(Duration.ofDays(7)).minusSeconds(60),
                            clock.instant().plus(Duration.ofDays(7)));
        });

        clock.advance(PAST_WINDOW);
        var after = ledger.position(owner.id());
        assertThat(after.pendingPaise()).isZero();
        assertThat(after.availablePaise()).isEqualTo(800);
        assertThat(after.pending()).isEmpty();
    }

    @Test
    void anOpenReportHoldsItsSessionsEarningsUntilItsResolved() throws Exception {
        var owner = payees.owner();
        var reported = payees.earn(owner.hostId(), 1_000);
        payees.earn(owner.hostId(), 500);
        var report = UUID.randomUUID();
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> holds.hold(report, reported.sessionId()));
        clock.advance(PAST_WINDOW);

        var held = ledger.position(owner.id());
        assertThat(held.availablePaise()).isEqualTo(400);
        assertThat(held.pendingPaise()).isEqualTo(800);
        assertThat(held.pending()).singleElement().satisfies(session -> {
            assertThat(session.sessionId()).isEqualTo(reported.sessionId());
            assertThat(session.held()).isTrue();
        });

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> holds.release(report));
        assertThat(ledger.position(owner.id()).availablePaise()).isEqualTo(1_200);
    }

    /** A laptop an admin has to decide about (ADR 0093): all it earned waits, old and new; the owner's other laptop doesn't. */
    @Test
    void aHeldLaptopsWholeBalanceWaitsUntilItsLetGo() throws Exception {
        var owner = payees.owner();
        payees.earn(owner.hostId(), 1_000);
        clock.advance(PAST_WINDOW);
        payees.earn(owner.hostId(), 500);
        var review = UUID.randomUUID();
        var transactions = new TransactionTemplate(transactionManager);
        transactions.executeWithoutResult(status -> holds.holdHost(review, owner.hostId()));

        clock.advance(PAST_WINDOW);
        assertThat(ledger.position(owner.id()).availablePaise()).isZero();
        assertThat(ledger.position(owner.id()).pendingPaise()).isEqualTo(1_200);
        assertThat(ledger.position(owner.id()).payablePaise()).isZero();

        transactions.executeWithoutResult(status -> holds.releaseHost(review));
        assertThat(ledger.position(owner.id()).availablePaise()).isEqualTo(1_200);
    }

    @Test
    void thePayoutsMoneyIsInFlightBeforeRazorpayXIsAskedAndPaidOnceProcessed() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);

        var outcome = payouts.create(owner.id(), "weekly", null, Paise.of(100));
        var payout = outcome.payout();
        assertThat(payout.status()).isEqualTo("created");
        assertThat(payout.grossPaise()).isEqualTo(800);
        assertThat(payout.tdsPaise())
                .as("an individual under the year's threshold")
                .isZero();
        assertThat(balance("payouts_in_flight", owner.id())).isEqualTo(800);
        assertThat(balance("host_payable", owner.hostId())).isZero();
        assertThat(RAZORPAYX.payouts())
                .noneMatch(their ->
                        payout.id().toString().equals(their.path("reference_id").asString()));

        payouts.send(payout.id());
        var sent = payouts.find(payout.id()).orElseThrow();
        assertThat(sent.status()).isEqualTo("processing");
        var their = RAZORPAYX.payout(sent.razorpayxId());
        assertThat(their.path("reference_id").asString()).isEqualTo(payout.id().toString());
        assertThat(their.path("amount").asLong()).isEqualTo(800);
        assertThat(their.path("mode").asString()).isEqualTo("UPI");
        assertThat(their.path("purpose").asString()).isEqualTo("payout");
        assertThat(their.path("narration").asString()).isEqualTo("IdleO earnings");

        // Sent again (an answer lost): the same idempotency key pays nothing twice.
        jdbc.update("update payouts.payouts set status = 'created' where id = ?", payout.id());
        payouts.send(payout.id());
        assertThat(RAZORPAYX.payouts().stream()
                        .filter(found -> payout.id()
                                .toString()
                                .equals(found.path("reference_id").asString())))
                .hasSize(1);

        var processed = RAZORPAYX.settle(sent.razorpayxId(), "processed");
        for (int i = 0; i < 10; i++) {
            payees.webhook(processed);
        }
        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("processed");
        assertThat(balance("payouts_in_flight", owner.id())).isZero();
        assertThat(balance("payouts_paid", owner.id())).isEqualTo(800);
        assertThat(jdbc.queryForObject(
                        "select count(*) from billing.ledger_entries where ref_type = 'payout_paid' and ref_id = ?",
                        Integer.class,
                        payout.id()))
                .isEqualTo(2);
        assertThat(Payees.told(jdbc, owner.id(), "payout-processed:" + payout.id()))
                .contains("left us for your UPI ID")
                .as("told once, whatever the number of events");

        // An event from before it ended, arriving late, changes nothing.
        payees.webhook(RAZORPAYX.event("payout.initiated", sent.razorpayxId()));
        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("processed");

        // The month's statement has it, with the month's totals; a month without payouts has none.
        var month = java.time.YearMonth.from(jdbc.queryForObject(
                        "select created_at from payouts.payouts where id = ?", java.sql.Timestamp.class, payout.id())
                .toInstant()
                .atZone(java.time.ZoneId.of("Asia/Kolkata")));
        assertThat(statement(owner, "month=" + month))
                .contains(payout.id().toString())
                .contains("total,,,,800,0,,0,800,");
        assertThat(statement(owner, "month=" + month.minusMonths(1)))
                .doesNotContain(payout.id().toString())
                .contains("total,,,,0,0,,0,0,");
        mvc.perform(get("/v1/payouts/statement?year=2026-27&month=" + month)
                        .header("Authorization", owner.bearer(clock)))
                .andExpect(status().isBadRequest());
    }

    private String statement(Payees.Owner owner, String period) throws Exception {
        return mvc.perform(
                        get("/v1/payouts/statement?format=csv&" + period).header("Authorization", owner.bearer(clock)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    @Autowired
    com.idleo.controlplane.identity.AccountHolds accountHolds;

    @Autowired
    com.idleo.controlplane.identity.AccountStandings standings;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    com.idleo.controlplane.identity.AuditTrail audit;

    private ResultActions suspend(UUID user, String cause, String reason) throws Exception {
        var admin = TestAdmins.signIn(mvc, jdbc, clock, Duration.ofDays(3_000));
        var body = cause == null
                ? "{\"reason\":\"" + reason + "\"}"
                : "{\"reason\":\"" + reason + "\",\"cause\":\"" + cause + "\"}";
        return mvc.perform(admin.as(post("/admin/v1/users/" + user + "/suspend")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)));
    }

    private void reinstate(UUID user) throws Exception {
        var admin = TestAdmins.signIn(mvc, jdbc, clock, Duration.ofDays(3_000));
        var asked = mvc.perform(admin.as(post("/admin/v1/users/" + user + "/unsuspend")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Looked into it, all fine.\"}")))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        TestAdmins.approve(mvc, jdbc, clock, asked);
    }

    @Test
    void aHostSuspendedForMisconductAsAHostIsNotPaidUntilTheSuspensionIsLifted() throws Exception {
        var owner = payees.earningAndVerified(2_000);
        clock.advance(PAST_WINDOW);
        suspend(owner.id(), "host_misconduct", "Ran renters' jobs on someone else's machine.")
                .andExpect(status().isOk())
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.suspensionCause")
                                .value("host_misconduct"));

        var held = payouts.create(owner.id(), "weekly", null, Paise.of(100));
        assertThat(held.payout()).isNull();
        assertThat(held.notPaid()).isEqualTo(PayoutService.NotPaid.ACCOUNT_HELD);
        assertThat(payouts.create(owner.id(), "final", null, Paise.of(100)).notPaid())
                .as("a final payout is held too")
                .isEqualTo(PayoutService.NotPaid.ACCOUNT_HELD);
        // The earnings are not lost: they wait, in full, and are paid once the suspension is lifted.
        assertThat(ledger.position(owner.id()).availablePaise()).isEqualTo(1_600);
        // The cause is in the audit row of the suspension, with the admin's words.
        assertThat(jdbc.queryForObject(
                        "select after ->> 'cause' from identity.audit_log where action = 'user.suspend' and target_id = ?",
                        String.class,
                        owner.id().toString()))
                .isEqualTo("host_misconduct");

        reinstate(owner.id());
        assertThat(standings.payoutsHeld(owner.id())).isFalse();
        var outcome = payouts.create(owner.id(), "weekly", null, Paise.of(100));
        assertThat(outcome.notPaid()).isNull();
        assertThat(outcome.payout().grossPaise()).isEqualTo(1_600);
    }

    @Test
    void anAccountSuspendedForAnyOtherReasonIsStillPaid() throws Exception {
        var plain = payees.earningAndVerified(2_000);
        var withCause = payees.earningAndVerified(2_000);
        var byTheWatch = payees.earningAndVerified(2_000);
        clock.advance(PAST_WINDOW);
        suspend(plain.id(), null, "Spam from this account.").andExpect(status().isOk());
        suspend(withCause.id(), "other", "Card testing from this account.").andExpect(status().isOk());
        transactionTemplate.executeWithoutResult(status -> accountHolds.hold(
                byTheWatch.id(),
                "A session was stopped.",
                com.idleo.controlplane.identity.AuditTrail.Actor.system("abuse-watch")));

        for (var owner : List.of(plain, withCause, byTheWatch)) {
            assertThat(standings.payoutsHeld(owner.id())).isFalse();
            var outcome = payouts.create(owner.id(), "weekly", null, Paise.of(100));
            assertThat(outcome.notPaid()).isNull();
            assertThat(outcome.payout().grossPaise()).isEqualTo(1_600);
        }
    }

    @Test
    void theWeeklyRunPassesOverAHeldAccountAndPaysTheOthers() throws Exception {
        var held = payees.earningAndVerified(200_000);
        var fine = payees.earningAndVerified(200_000);
        clock.advance(PAST_WINDOW);
        suspend(held.id(), "host_misconduct", "Ran renters' jobs on someone else's machine.")
                .andExpect(status().isOk());

        clock.advance(Duration.ofDays(900));
        runs.weekly();
        // The week's batch is a preview until it's released (ADR 0055): the held account is left out of it.
        var batch = jdbc.queryForObject(
                "select r.id from payouts.runs r join payouts.batch_items i on i.run_id = r.id"
                        + " where r.kind = 'weekly' and i.user_id = ?",
                UUID.class,
                held.id());
        assertThat(jdbc.queryForObject(
                        "select left_out from payouts.batch_items where run_id = ? and user_id = ?",
                        String.class,
                        batch,
                        held.id()))
                .isEqualTo("account_held");
        runs.release(batch, UUID.randomUUID(), com.idleo.controlplane.identity.AuditTrail.Actor.operator("test"));

        assertThat(jdbc.queryForObject(
                        "select count(*) from payouts.payouts where user_id = ?", Integer.class, held.id()))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "select count(*) from payouts.payouts where user_id = ?", Integer.class, fine.id()))
                .isOne();
    }

    @Test
    void aSuspensionCauseIsOnlyKeptWhileTheAccountIsSuspended() throws Exception {
        var owner = payees.earningAndVerified(2_000);
        suspend(owner.id(), "host_misconduct", "Ran renters' jobs on someone else's machine.")
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject(
                        "select suspension_cause from identity.users where id = ?", String.class, owner.id()))
                .isEqualTo("host_misconduct");

        reinstate(owner.id());

        assertThat(jdbc.queryForObject(
                        "select suspension_cause from identity.users where id = ?", String.class, owner.id()))
                .isNull();
        suspend(owner.id(), "bogus", "Some reason here.").andExpect(status().isBadRequest());
    }

    @Test
    void aSecondPayoutWaitsForTheFirstAndTwoRunsOnOneDayAreOne() throws Exception {
        var owner = payees.earningAndVerified(2_000);
        clock.advance(PAST_WINDOW);
        paid(owner);
        payees.earn(owner.hostId(), 500);
        clock.advance(PAST_WINDOW);
        assertThat(payouts.create(owner.id(), "weekly", null, Paise.of(100)).notPaid())
                .isEqualTo(PayoutService.NotPaid.IN_PROGRESS);

        // A day nobody else's test runs on: the weekly run claims it once.
        clock.advance(Duration.ofDays(700));
        runs.weekly();
        runs.weekly();
        assertThat(jdbc.queryForList(
                        "select cast(r.pays_at at time zone 'Asia/Kolkata' as text) from payouts.runs r"
                                + " join payouts.batch_items i on i.run_id = r.id where r.kind = 'weekly' and i.user_id = ?",
                        String.class,
                        owner.id()))
                .singleElement()
                .asString()
                .as("a Monday in India, in one batch")
                .endsWith("10:00:00");
    }

    @Test
    void aHostIsPaidOnTheirOwnMondayAndOnceAWeekWhicheverWayTheyMove() throws Exception {
        var owner = payees.earningAndVerified(200_000);
        // Somebody else in each, so each has its own batch.
        var indian = payees.earningAndVerified(200_000);
        var berliner = payees.earningAndVerified(200_000);
        var late = payees.earningAndVerified(200_000);
        jdbc.update("update payouts.methods set confirmed_at = '2032-08-16T08:02:00Z' where user_id = ?", late.id());
        move(owner, "Europe/Berlin");
        move(berliner, "Europe/Berlin");
        // Monday 9 August 2032: the batch is Berlin's, at 10:00 there.
        clock.advance(Duration.between(clock.instant(), Instant.parse("2032-08-09T07:59:00Z")));
        runs.weekly();
        assertThat(batches(owner)).as("10:00 hasn't come in Berlin this week").containsExactly("2032-08-02T08:00:00Z");
        assertThat(runs.nextPayday(owner.id())).isEqualTo("2032-08-09T08:00:00Z");
        clock.advance(Duration.ofMinutes(1));
        runs.weekly();
        assertThat(batches(owner)).containsExactly("2032-08-02T08:00:00Z", "2032-08-09T08:00:00Z");

        // They fly west: New York's Monday comes later the same day, and they've been paid.
        move(owner, "America/New_York");
        clock.advance(Duration.ofHours(8));
        runs.weekly();
        assertThat(batches(owner)).hasSize(2);

        // And to India, just after its Monday 10:00: theirs is missed, so the next batch made has them.
        clock.advance(Duration.between(clock.instant(), Instant.parse("2032-08-16T05:00:00Z")));
        runs.weekly();
        assertThat(batches(indian)).last().isEqualTo("2032-08-16T04:30:00Z");
        move(owner, "Asia/Kolkata");
        runs.weekly();
        assertThat(batches(owner)).hasSize(2);
        clock.advance(Duration.between(clock.instant(), Instant.parse("2032-08-16T08:05:00Z")));
        runs.weekly();
        assertThat(batches(owner)).hasSize(3).last().isEqualTo("2032-08-16T08:00:00Z");
        assertThat(batches(late)).as("said where only after their Monday").isEmpty();
    }

    private void move(Payees.Owner owner, String zone) {
        jdbc.update("update identity.users set time_zone = ? where id = ?", zone, owner.id());
    }

    private List<String> batches(Payees.Owner owner) {
        return jdbc.query(
                "select r.pays_at from payouts.runs r join payouts.batch_items i on i.run_id = r.id"
                        + " where r.kind = 'weekly' and i.user_id = ? order by r.pays_at",
                (rs, n) -> rs.getTimestamp(1).toInstant().toString(),
                owner.id());
    }

    @Test
    void aFailedPayoutComesBackAndTheNextRunTriesAgain() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);
        var first = paid(owner);

        payees.webhook(RAZORPAYX.settle(first.razorpayxId(), "failed"));

        var failed = payouts.find(first.id()).orElseThrow();
        assertThat(failed.status()).isEqualTo("failed");
        assertThat(failed.statusReason()).isEqualTo("bank_account_closed");
        assertThat(balance("payouts_in_flight", owner.id())).isZero();
        assertThat(balance("host_payable", owner.hostId())).isEqualTo(800);
        assertThat(Payees.told(jdbc, owner.id(), "payout-failed:" + first.id())).contains("back in your earnings");

        var second = paid(owner);
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.netPaise()).isEqualTo(800);
        assertThat(second.status()).isEqualTo("processing");
    }

    @Test
    void aPayoutRazorpayXRefusesComesBackAtOnce() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);
        jdbc.update("update payouts.methods set fund_account_id = 'fa_nobodyknowsit' where user_id = ?", owner.id());

        var created = payouts.create(owner.id(), "weekly", null, Paise.of(100)).payout();
        assertThat(balance("payouts_in_flight", owner.id())).isEqualTo(800);
        payouts.send(created.id());

        assertThat(payouts.find(created.id()).orElseThrow().status()).isEqualTo("failed");
        assertThat(balance("payouts_in_flight", owner.id())).isZero();
        assertThat(balance("host_payable", owner.hostId())).isEqualTo(800);
    }

    @Test
    void aReversedPayoutComesBackAndWaitsForTheUpiIdToBeCheckedAgain() throws Exception {
        var vpa = "rev" + UUID.randomUUID().toString().substring(0, 6) + "@okaxis";
        var owner = payees.verified(payees.owner(), vpa);
        payees.earn(owner.hostId(), 1_000);
        clock.advance(PAST_WINDOW);
        var payout = paid(owner);
        payees.webhook(RAZORPAYX.settle(payout.razorpayxId(), "processed"));
        assertThat(balance("payouts_paid", owner.id())).isEqualTo(800);

        payees.webhook(RAZORPAYX.settle(payout.razorpayxId(), "reversed"));

        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("reversed");
        assertThat(balance("payouts_paid", owner.id())).isZero();
        assertThat(balance("host_payable", owner.hostId())).isEqualTo(800);
        assertThat(jdbc.queryForObject(
                        "select state from payouts.methods where user_id = ? order by checked_at desc limit 1",
                        String.class,
                        owner.id()))
                .isEqualTo("suspect");
        assertThat(payouts.create(owner.id(), "weekly", null, Paise.of(100)).notPaid())
                .isEqualTo(PayoutService.NotPaid.NO_METHOD);

        // The same UPI ID checked again: no change, so no hold.
        var check = payees.check(owner, vpa);
        var confirmed = payees.confirm(owner, check.get("id").asString());
        assertThat(confirmed.get("state").asString()).isEqualTo("active");
        assertThat(confirmed.get("holdUntil").isNull()).isTrue();
        assertThat(paid(owner).netPaise()).isEqualTo(800);
    }

    @Test
    void theStatusPollCatchesAWebhookThatNeverCame() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);
        var payout = paid(owner);
        RAZORPAYX.quietly(payout.razorpayxId(), "processed");
        jdbc.update("update payouts.payouts set updated_at = updated_at - interval '1 hour' where id = ?", payout.id());

        payouts.poll();

        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("processed");
        assertThat(balance("payouts_paid", owner.id())).isEqualTo(800);
    }

    /** RazorpayX's word can reach us before the answer to our own request does, and older words can follow it. */
    @Test
    void aProcessedEventBeforeOurOwnAnswerPaysOnceAndWhatFollowsChangesNothing() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);
        var payout = paid(owner);
        // As if RazorpayX's answer had never reached us: it has the payout, and we have neither its id nor its state.
        jdbc.update(
                "update payouts.payouts set status = 'created', razorpayx_id = null, sent_at = null where id = ?",
                payout.id());

        payees.webhook(RAZORPAYX.settle(payout.razorpayxId(), "processed"));

        var processed = payouts.find(payout.id()).orElseThrow();
        assertThat(processed.status()).isEqualTo("processed");
        assertThat(processed.razorpayxId()).isEqualTo(payout.razorpayxId());
        assertThat(balance("payouts_in_flight", owner.id())).isZero();
        assertThat(balance("payouts_paid", owner.id())).isEqualTo(800);

        payees.webhook(RAZORPAYX.event("payout.initiated", payout.razorpayxId()));
        payouts.send(payout.id());

        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("processed");
        assertThat(balance("payouts_paid", owner.id())).isEqualTo(800);
        assertThat(RAZORPAYX.asked(payout.id().toString())).isOne();
    }

    @Autowired
    PayoutReconciliation reconciliation;

    @Autowired
    io.micrometer.core.instrument.MeterRegistry meters;

    @Test
    void aPayoutUnknownForDaysStaysInFlightIsNeverMadeAgainAndIsCounted() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);
        var payout = paid(owner);

        for (int day = 0; day < 4; day++) {
            clock.advance(Duration.ofDays(1));
            payouts.poll();
            payouts.resend();
        }
        payees.earn(owner.hostId(), 500);
        clock.advance(PAST_WINDOW);

        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("processing");
        assertThat(balance("payouts_in_flight", owner.id())).isEqualTo(800);
        assertThat(balance("payouts_paid", owner.id())).isZero();
        assertThat(balance("host_payable", owner.hostId()))
                .as("only what was earned since")
                .isEqualTo(400);
        assertThat(payouts.create(owner.id(), "weekly", null, Paise.of(100)).notPaid())
                .isEqualTo(PayoutService.NotPaid.IN_PROGRESS);
        assertThat(RAZORPAYX.asked(payout.id().toString())).isOne();
        reconciliation.count();
        assertThat(meters.get("payouts.stuck").gauge().value()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void aChangedUpiIdHoldsPayoutsFor48HoursAndTellsTheHost() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);
        var check = payees.check(owner, "changed" + UUID.randomUUID().toString().substring(0, 6) + "@ybl");
        var changed = payees.confirm(owner, check.get("id").asString());

        assertThat(changed.get("state").asString()).isEqualTo("active");
        var hold = java.time.Instant.parse(changed.get("holdUntil").asString());
        assertThat(hold)
                .isBetween(
                        clock.instant().plus(Duration.ofHours(48)).minusSeconds(60),
                        clock.instant().plus(Duration.ofHours(48)));
        assertThat(payouts.create(owner.id(), "weekly", null, Paise.of(100)).notPaid())
                .isEqualTo(PayoutService.NotPaid.ON_HOLD);
        assertThat(Payees.told(
                        jdbc,
                        owner.id(),
                        "payout-method-changed:" + check.get("id").asString()))
                .contains("Your payout UPI ID was changed. Not you? Contact us.");

        clock.advance(Duration.ofHours(49));
        assertThat(paid(owner).fundAccountId())
                .isEqualTo(jdbc.queryForObject(
                        "select fund_account_id from payouts.methods where id = ?",
                        String.class,
                        UUID.fromString(check.get("id").asString())));
    }

    @Test
    void confirmingAUpiIdNeedsAFreshSignIn() throws Exception {
        var owner = payees.owner();
        payees.submitPan(owner, Payees.pan(), "Asha Rao");
        var check = payees.check(owner, "fresh" + UUID.randomUUID().toString().substring(0, 6) + "@okhdfc");
        var stale = com.idleo.controlplane.TestUsers.bearer(
                owner.subject(), owner.email(), clock.instant().minus(Duration.ofMinutes(30)), Payees.LIFETIME);

        mvc.perform(post("/v1/payout-details/upi-checks/" + check.get("id").asString() + "/confirm")
                        .header("Authorization", stale))
                .andExpect(status().isForbidden());
    }

    @Test
    void aLowNameMatchGoesToAnAdminWhoseApprovalIsAudited() throws Exception {
        var owner = payees.owner();
        payees.submitPan(owner, Payees.pan(), "Asha Rao");
        var check = payees.check(owner, "lowmatch@okicici");
        assertThat(check.get("nameMatchScore").asInt()).isEqualTo(42);
        assertThat(payees.confirm(owner, check.get("id").asString())
                        .get("state")
                        .asString())
                .isEqualTo("review");
        payees.earn(owner.hostId(), 1_000);
        clock.advance(PAST_WINDOW);
        assertThat(payouts.create(owner.id(), "weekly", null, Paise.of(100)).notPaid())
                .isEqualTo(PayoutService.NotPaid.NO_METHOD);

        var admin = TestAdmins.signIn(mvc, jdbc, clock, Payees.LIFETIME);
        mvc.perform(admin.as(post("/admin/v1/payouts/verifications/upi-ids/"
                                + check.get("id").asString() + "/approve"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"bank name is the PAN name with initials\"}"))
                .andExpect(status().isOk());

        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.audit_log where action = 'payout_method.approve' and target_id = ?",
                        Integer.class,
                        check.get("id").asString()))
                .isEqualTo(1);
        assertThat(paid(owner).netPaise()).isEqualTo(800);
    }

    @Test
    void anInvalidUpiIdIsAFailedCheckThatCantBeConfirmed() throws Exception {
        var owner = payees.owner();
        payees.submitPan(owner, Payees.pan(), "Asha Rao");
        var check = payees.check(owner, "invalid@okicici");
        assertThat(check.get("state").asString()).isEqualTo("failed");
        assertThat(check.get("failure").asString()).contains("isn't active");

        mvc.perform(post("/v1/payout-details/upi-checks/" + check.get("id").asString() + "/confirm")
                        .header("Authorization", owner.bearer(clock)))
                .andExpect(status().isConflict());
    }

    @Test
    void aBusinessPanHasTaxDeductedFromItsFirstPayout() throws Exception {
        var owner = payees.owner();
        assertThat(payees.submitPan(owner, "ABCCE1234F", "Rao Compute LLP")
                        .get("holder")
                        .asString())
                .isEqualTo("business");
        var check = payees.check(owner, "raocompute@okicici");
        payees.confirm(owner, check.get("id").asString());
        payees.earn(owner.hostId(), 100_000);
        clock.advance(PAST_WINDOW);

        var payout = paid(owner);

        assertThat(payout.grossPaise()).isEqualTo(80_000);
        assertThat(payout.tdsPaise()).as("0.1% of ₹800").isEqualTo(80);
        assertThat(payout.netPaise()).isEqualTo(79_920);
        assertThat(payout.tdsSection()).isEqualTo("194-O");
        assertThat(jdbc.queryForObject("""
                        select coalesce(sum(amount_paise), 0) from billing.ledger_entries
                        where account = 'tds_payable' and ref_id = ?
                        """, Long.class, payout.id())).isEqualTo(80);
    }

    @Test
    void theSummaryShowsWhatsPendingAvailableAndNext() throws Exception {
        var owner = payees.owner();
        payees.earn(owner.hostId(), 1_000);

        JsonNode summary = Payees.JSON.readTree(
                mvc.perform(get("/v1/payouts/summary").header("Authorization", owner.bearer(clock)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());

        assertThat(summary.get("pendingPaise").asLong()).isEqualTo(800);
        assertThat(summary.get("availablePaise").asLong()).isZero();
        assertThat(summary.get("blockedBy").asString()).isEqualTo("no-pan");
        assertThat(summary.get("pending").get(0).get("machineName").asString()).isEqualTo("Payee laptop");
        var next = java.time.Instant.parse(summary.get("nextPayoutAt").asString())
                .atZone(java.time.ZoneId.of("Asia/Kolkata"));
        assertThat(next.getDayOfWeek()).isEqualTo(java.time.DayOfWeek.MONDAY);
        assertThat(next.getHour()).isEqualTo(10);
    }

    @Test
    void aWebhookWithoutRazorpayXsSignatureIsRefused() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);
        var payout = paid(owner);
        var forged = FakeRazorpayX.resign(RAZORPAYX.settle(payout.razorpayxId(), "processed"), "not-the-secret");

        mvc.perform(post("/v1/payouts/razorpayx/webhook")
                        .header("X-Razorpay-Signature", forged.signature())
                        .header("x-razorpay-event-id", forged.eventId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(forged.body()))
                .andExpect(status().isUnauthorized());
        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("processing");
    }

    @Test
    @Tag(Races.TAG)
    void fiftyPayoutsSendsAndProcessedEventsPayTheHostOnce() throws Exception {
        var owner = payees.earningAndVerified(1_000);
        clock.advance(PAST_WINDOW);

        var created = Races.atOnce(() -> payouts.create(owner.id(), "weekly", null, Paise.of(100)));
        assertThat(created).allSatisfy(outcome -> assertThat(outcome.thrown()).isNull());
        var made = created.stream()
                .filter(outcome -> outcome.value().notPaid() == null)
                .map(outcome -> outcome.value().payout())
                .toList();
        assertThat(made).as("one payout").hasSize(1);
        var payout = made.getFirst();
        assertThat(balance("payouts_in_flight", owner.id())).isEqualTo(800);
        assertThat(balance("host_payable", owner.hostId())).isZero();

        var sent = Races.atOnce(() -> {
            payouts.send(payout.id());
            return true;
        });
        assertThat(sent).allSatisfy(outcome -> assertThat(outcome.thrown()).isNull());
        assertThat(RAZORPAYX.asked(payout.id().toString()))
                .as("RazorpayX asked once")
                .isOne();
        assertThat(RAZORPAYX.payouts().stream()
                        .filter(their -> payout.id()
                                .toString()
                                .equals(their.path("reference_id").asString())))
                .hasSize(1);

        var processed = RAZORPAYX.settle(payouts.find(payout.id()).orElseThrow().razorpayxId(), "processed");
        var told = Races.atOnce(() -> {
            payees.webhook(processed);
            return true;
        });
        assertThat(told).allSatisfy(outcome -> assertThat(outcome.thrown()).isNull());
        assertThat(payouts.find(payout.id()).orElseThrow().status()).isEqualTo("processed");
        assertThat(balance("payouts_in_flight", owner.id())).isZero();
        assertThat(balance("payouts_paid", owner.id())).isEqualTo(800);
        assertThat(jdbc.queryForObject(
                        "select count(*) from billing.ledger_entries where ref_type = 'payout_paid' and ref_id = ?",
                        Integer.class,
                        payout.id()))
                .isEqualTo(2);
        Races.ledgerHolds(jdbc);
    }
}
