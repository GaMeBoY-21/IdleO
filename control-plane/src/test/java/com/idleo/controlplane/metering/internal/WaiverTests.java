package com.idleo.controlplane.metering.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.TestRates;
import com.idleo.controlplane.TestTime;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionCharges;
import com.idleo.controlplane.billing.internal.TestCredit;
import com.idleo.controlplane.sessions.MeteredSessions;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Minutes lost with a host are given back (ADR 0017): never charged if unsettled, refunded once, in the original
 * proportions, if settled.
 */
@ControlPlaneTest
class WaiverTests {

    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final UUID HOST = UUID.randomUUID();

    @Autowired
    ApplicationContext context;

    @Autowired
    MutableClock clock;

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    SessionCharges charges;

    @Autowired
    CreditReservations reservations;

    private final FakeMeteredSessions sessions = new FakeMeteredSessions();
    private Settlements settlements;
    private Waivers waivers;
    private Instant startedAt;

    private final KeptFromTheTick kept = new KeptFromTheTick();

    @BeforeEach
    void setUp() {
        startedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS).minus(Duration.ofMinutes(40));
        settlements = new Settlements(sessions, charges, reservations, jdbc);
        waivers = new Waivers(sessions, charges, jdbc, TestRates.none());
    }

    @AfterEach
    void closeWhatsLeft() {
        kept.close(jdbcTemplate, clock);
    }

    private record Fixture(UUID sessionId, UUID renterId) {}

    /** A renter with 10,000 paise and a session at 2 paise a minute, its attempt 1 running from minute 0. */
    private Fixture session() throws Exception {
        var renterId = TestUsers.signUp(mvc).id();
        var sessionId = UUID.randomUUID();
        TestCredit.grant(context, renterId, 10_000);
        sessions.put(
                new MeteredSessions.Session(sessionId, renterId, Paise.of(100_000), startedAt, 1, HOST, true),
                new MeteredSessions.Attempt(
                        1, HOST, TestRates.inr(2), TestRates.inr(2), null, 0, startedAt, startedAt, null));
        jdbcTemplate.update(
                "insert into metering.metered_sessions"
                        + " (session_id, renter_id, started_at, max_spend_paise, next_window_at, created_at, turn_at)"
                        + " values (?, ?, ?, ?, ?, ?, " + KeptFromTheTick.TURN_AT + ")",
                sessionId,
                renterId,
                Timestamp.from(startedAt),
                100_000,
                Timestamp.from(startedAt.plus(Duration.ofMinutes(15))),
                TestTime.sqlNow());
        tx(() -> reservations.reserve(renterId, sessionId, Paise.of(60)));
        kept.add(sessionId);
        return new Fixture(sessionId, renterId);
    }

    /** Minutes {@code from} to {@code from + count - 1}, seen by both witnesses. */
    private void minutes(UUID sessionId, int from, int count) {
        minutes(sessionId, from, count, 1);
    }

    /** Attempt {@code attempt}'s minutes {@code from} on, labelled from minute 0 by their index as metering does. */
    private void minutes(UUID sessionId, int from, int count, int attempt) {
        for (int index = from; index < from + count; index++) {
            jdbcTemplate.update(
                    "insert into metering.usage_minutes (session_id, minute_index, minute_at, agent_reported,"
                            + " agent_attempt, gpu_seconds, lease_alive, lease_checked, lease_attempt)"
                            + " values (?, ?, ?, true, ?, 60, true, true, ?)",
                    sessionId,
                    index,
                    Timestamp.from(startedAt.plus(MINUTE.multipliedBy(index))),
                    attempt,
                    attempt);
        }
    }

    private Settlements.Metered metered(Fixture fixture) {
        return jdbc.sql(Settlements.Metered.SELECT)
                .param("sessionId", fixture.sessionId())
                .query(Settlements.Metered::of)
                .single();
    }

    private Money settle(Fixture fixture, @Nullable Instant windowEnd) {
        return new TransactionTemplate(transactionManager)
                .execute(status -> settlements.settle(metered(fixture), windowEnd, clock.instant()));
    }

    private void waive(Fixture fixture, @Nullable Instant checkpointAt) {
        tx(() -> waivers.waive(fixture.sessionId(), 1, checkpointAt, clock.instant()));
    }

    private void tx(Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> work.run());
    }

    private long balance(UUID renterId) {
        return jdbcTemplate.queryForObject(
                "select balance_paise from billing.wallets where user_id = ?", Long.class, renterId);
    }

    private List<String> ledger(UUID txnId) {
        return jdbcTemplate.queryForList(
                "select account || ':' || direction || ':' || amount_paise from billing.ledger_entries"
                        + " where txn_id = ? order by account",
                String.class,
                txnId);
    }

    private int waived(UUID sessionId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from metering.usage_minutes where session_id = ? and waived",
                Integer.class,
                sessionId);
    }

    @Test
    void aRefundReversesAPartInItsOwnProportions() {
        var part = new SessionCharges.HostShare(HOST, Paise.of(20), Paise.of(16));

        assertThat(Waivers.refundPart(part, Paise.of(20), null))
                .as("the whole part: exactly what each was credited")
                .isEqualTo(new SessionCharges.RefundPart(HOST, Paise.of(16), Paise.of(4)));
        assertThat(Waivers.refundPart(part, Paise.of(12), null))
                .as("12 of 20: the host gives back 9.6, rounded down, the platform the rest")
                .isEqualTo(new SessionCharges.RefundPart(HOST, Paise.of(9), Paise.of(3)));
        assertThat(Waivers.refundPart(part, Paise.ZERO, null))
                .isEqualTo(new SessionCharges.RefundPart(HOST, Paise.ZERO, Paise.ZERO));
        // 7 paise at 20%: the host got 5, the platform 2; refunding 2 of it takes 1 from each.
        assertThat(Waivers.refundPart(new SessionCharges.HostShare(HOST, Paise.of(7), Paise.of(5)), Paise.of(2), null))
                .isEqualTo(new SessionCharges.RefundPart(HOST, Paise.of(1), Paise.of(1)));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Waivers.refundPart(part, Paise.of(21), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLaterAttemptIsGivenBackFromItsOwnFirstRunningNotFromWhenItsHostAccepted() throws Exception {
        var fixture = session();
        // Attempt 1 ran ten minutes and was lost. Attempt 2's host accepted at minute 10, so its minutes are numbered
        // from
        // 11, but it spent eight minutes pulling the image and only ran from minute 18. It was lost too, with no
        // checkpoint.
        var other = UUID.randomUUID();
        sessions.put(
                new MeteredSessions.Session(
                        fixture.sessionId(), fixture.renterId(), Paise.of(100_000), startedAt, 2, other, true),
                new MeteredSessions.Attempt(
                        1,
                        HOST,
                        TestRates.inr(2),
                        TestRates.inr(2),
                        null,
                        0,
                        startedAt,
                        startedAt,
                        startedAt.plus(Duration.ofMinutes(10))),
                new MeteredSessions.Attempt(
                        2,
                        other,
                        TestRates.inr(2),
                        TestRates.inr(2),
                        null,
                        11,
                        startedAt.plus(Duration.ofMinutes(10)),
                        startedAt.plus(Duration.ofMinutes(18)),
                        null));
        minutes(fixture.sessionId(), 11, 6, 2);

        tx(() -> waivers.waive(fixture.sessionId(), 2, null, clock.instant()));

        assertThat(waived(fixture.sessionId()))
                .as("every minute of its lost work")
                .isEqualTo(6);
    }

    @Test
    void minutesAfterTheCheckpointThatWereNeverSettledAreNeverCharged() throws Exception {
        var fixture = session();
        minutes(fixture.sessionId(), 0, 10);

        // The checkpoint was written 4.5 minutes in: minute 4, half of which was lost, is given back too.
        waive(fixture, startedAt.plus(Duration.ofSeconds(270)));

        assertThat(waived(fixture.sessionId())).isEqualTo(6);
        assertThat(ledger(Waivers.txnId(fixture.sessionId(), 1)))
                .as("nothing was settled: nothing to refund")
                .isEmpty();
        assertThat(settle(fixture, null)).isEqualTo(Paise.of(4 * 2));
        assertThat(balance(fixture.renterId())).isEqualTo(10_000 - 8);
        assertThat(settlements.chargedNet(metered(fixture))).isEqualTo(Paise.of(8));
    }

    @Test
    void minutesAlreadySettledAreRefundedOnceInOneReversingTransaction() throws Exception {
        var fixture = session();
        minutes(fixture.sessionId(), 0, 10);
        assertThat(settle(fixture, null)).isEqualTo(Paise.of(20));

        waive(fixture, startedAt.plus(Duration.ofSeconds(270)));
        waive(fixture, startedAt.plus(Duration.ofSeconds(270)));

        // 6 of the 10 settled minutes: 12 of the 20 paise. The host was credited 16 of 20 and gives back 9.
        var refund = Waivers.txnId(fixture.sessionId(), 1);
        assertThat(ledger(refund))
                .containsExactly("host_payable:debit:9", "platform_revenue:debit:3", "renter_wallet:credit:12");
        assertThat(balance(fixture.renterId())).isEqualTo(10_000 - 20 + 12);
        assertThat(settlements.chargedNet(metered(fixture))).isEqualTo(Paise.of(8));
        assertThat(jdbcTemplate.queryForMap(
                        "select refunded_minutes, refunded_paise, host_refund_paise, platform_refund_paise"
                                + " from metering.waivers where session_id = ?",
                        fixture.sessionId()))
                .containsEntry("refunded_minutes", 6)
                .containsEntry("refunded_paise", 12L)
                .containsEntry("host_refund_paise", 9L)
                .containsEntry("platform_refund_paise", 3L);
        assertThat(jdbcTemplate.queryForObject(
                        "select count(*) from metering.usage_minutes where session_id = ? and refund_txn = ?",
                        Integer.class,
                        fixture.sessionId(),
                        refund))
                .isEqualTo(6);
        assertThat(settle(fixture, null)).isEqualTo(Paise.ZERO);
    }

    @Test
    void aWaiverAcrossSettledAndUnsettledMinutesRefundsOnlyWhatWasCharged() throws Exception {
        var fixture = session();
        minutes(fixture.sessionId(), 0, 10);
        assertThat(settle(fixture, startedAt.plus(Duration.ofMinutes(6)))).isEqualTo(Paise.of(12));

        waive(fixture, startedAt.plus(Duration.ofSeconds(210)));

        // Minutes 3 to 5 were settled (6 of the window's 12 paise; the host had 9 of them), 6 to 9 weren't.
        assertThat(ledger(Waivers.txnId(fixture.sessionId(), 1)))
                .containsExactly("host_payable:debit:4", "platform_revenue:debit:2", "renter_wallet:credit:6");
        assertThat(settle(fixture, null)).isEqualTo(Paise.ZERO);
        assertThat(settlements.chargedNet(metered(fixture))).isEqualTo(Paise.of(6));
        assertThat(balance(fixture.renterId())).isEqualTo(10_000 - 6);
    }

    @Test
    void anAttemptWithNoCheckpointGivesBackEveryMinute() throws Exception {
        var fixture = session();
        minutes(fixture.sessionId(), 0, 5);
        assertThat(settle(fixture, null)).isEqualTo(Paise.of(10));

        waive(fixture, null);

        assertThat(ledger(Waivers.txnId(fixture.sessionId(), 1)))
                .containsExactly("host_payable:debit:8", "platform_revenue:debit:2", "renter_wallet:credit:10");
        assertThat(balance(fixture.renterId())).isEqualTo(10_000);
        assertThat(settlements.chargedNet(metered(fixture))).isEqualTo(Paise.ZERO);
    }

    @Test
    void minutesThatArriveAfterTheWaiverAreNeverCharged() throws Exception {
        var fixture = session();
        minutes(fixture.sessionId(), 0, 3);
        waive(fixture, startedAt.plus(Duration.ofSeconds(120)));

        // The agent reconnects and resends minutes it had kept.
        minutes(fixture.sessionId(), 3, 4);

        assertThat(settle(fixture, null)).as("minutes 0 and 1 only").isEqualTo(Paise.of(4));
        tx(() -> waivers.waiveLateMinutes(fixture.sessionId()));
        assertThat(waived(fixture.sessionId())).isEqualTo(5);
        assertThat(ledger(Waivers.txnId(fixture.sessionId(), 1))).isEmpty();
    }
}
