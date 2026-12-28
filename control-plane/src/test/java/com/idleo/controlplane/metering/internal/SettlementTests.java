package com.idleo.controlplane.metering.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.TestRates;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionCharges;
import com.idleo.controlplane.billing.SessionRefunds;
import com.idleo.controlplane.billing.internal.TestCredit;
import com.idleo.controlplane.sessions.MeteredSessions;
import com.idleo.controlplane.sessions.SessionControl;
import com.idleo.controlplane.sessions.SessionMilestones;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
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
 * Settling minutes (ADR 0017): exactly once, in integer paise, never past the cap or the credit. Every time here comes
 * from the context's clock, which another test may have moved. The sessions are only in this test's fake, so their rows
 * are {@link KeptFromTheTick}, and an end, which would make one the tick's due, is made under the row's lock, in the
 * test's own turn.
 */
@ControlPlaneTest
class SettlementTests {

    private static final Duration MINUTE = Duration.ofMinutes(1);

    @Autowired
    ApplicationContext context;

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

    @Autowired
    SessionRefunds refunds;

    @Autowired
    MutableClock clock;

    private final FakeMeteredSessions sessions = new FakeMeteredSessions();
    private Settlements settlements;
    private Instant startedAt;
    private final KeptFromTheTick kept = new KeptFromTheTick();

    @BeforeEach
    void setUp() {
        settlements = new Settlements(sessions, charges, reservations, jdbc);
        startedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS).minus(Duration.ofMinutes(40));
    }

    @AfterEach
    void closeWhatsLeft() {
        kept.close(jdbcTemplate, clock);
    }

    private record Fixture(UUID sessionId, UUID renterId, UUID hostId) {}

    /** A renter with {@code credit}, a session at {@code price} capped at {@code maxSpend}, and its 30-minute hold. */
    private Fixture session(long credit, int price, long maxSpend) {
        UUID renterId;
        try {
            renterId = TestUsers.signUp(mvc).id();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        var sessionId = UUID.randomUUID();
        var hostId = UUID.randomUUID();
        if (credit > 0) {
            TestCredit.grant(context, renterId, credit);
        }
        sessions.put(
                new MeteredSessions.Session(sessionId, renterId, Paise.of(maxSpend), startedAt, 1, hostId, true),
                new MeteredSessions.Attempt(
                        1, hostId, TestRates.inr(price), TestRates.inr(price), null, 0, startedAt, startedAt, null));
        jdbcTemplate.update(
                "insert into metering.metered_sessions"
                        + " (session_id, renter_id, started_at, max_spend_paise, next_window_at, created_at, turn_at)"
                        + " values (?, ?, ?, ?, ?, ?, " + KeptFromTheTick.TURN_AT + ")",
                sessionId,
                renterId,
                Timestamp.from(startedAt),
                maxSpend,
                Timestamp.from(startedAt.plus(Duration.ofMinutes(15))),
                Timestamp.from(clock.instant()));
        kept.add(sessionId);
        var hold = reservations.holdFor(TestRates.inr(price), Paise.of(maxSpend));
        tx(() -> reservations.reserve(renterId, sessionId, hold));
        return new Fixture(sessionId, renterId, hostId);
    }

    private void minutes(UUID sessionId, int from, int count, boolean agent, boolean lease) {
        for (int index = from; index < from + count; index++) {
            jdbcTemplate.update(
                    "insert into metering.usage_minutes (session_id, minute_index, minute_at, agent_reported,"
                            + " agent_attempt, gpu_seconds, lease_alive, lease_checked, lease_attempt)"
                            + " values (?, ?, ?, ?, ?, ?, ?, true, 1)",
                    sessionId,
                    index,
                    Timestamp.from(startedAt.plus(MINUTE.multipliedBy(index))),
                    agent,
                    agent ? 1 : null,
                    agent ? 60 : null,
                    lease);
        }
    }

    private Settlements.Metered metered(Fixture fixture) {
        return jdbc.sql(Settlements.Metered.SELECT)
                .param("sessionId", fixture.sessionId())
                .query(Settlements.Metered::of)
                .single();
    }

    private Money settle(Fixture fixture, Instant windowEnd) {
        return new TransactionTemplate(transactionManager)
                .execute(status -> settlements.settle(metered(fixture), windowEnd, clock.instant()));
    }

    private void tx(Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> work.run());
    }

    /** Gives the session its turn. */
    private void turn(MeteringJobs jobs, UUID sessionId) {
        turn(jobs, sessionId, () -> {});
    }

    /**
     * Gives the session its turn under its row's lock, once {@code first} has changed it there: a row kept out of the
     * tick's turn has it for this turn only, and is kept out again after.
     */
    private void turn(MeteringJobs jobs, UUID sessionId, Runnable first) {
        tx(() -> {
            jdbcTemplate.queryForList(
                    "select 1 from metering.metered_sessions where session_id = ? for update", sessionId);
            first.run();
            int keptOut = jdbcTemplate.update(
                    "update metering.metered_sessions set turn_at = null where session_id = ? and turn_at = "
                            + KeptFromTheTick.TURN_AT,
                    sessionId);
            jobs.meter(sessionId);
            if (keptOut == 1) {
                jdbcTemplate.update(
                        "update metering.metered_sessions set turn_at = " + KeptFromTheTick.TURN_AT
                                + " where session_id = ?",
                        sessionId);
            }
        });
    }

    /** Ends the session {@code ago}: under its lock, in the turn that follows, never where the tick could take it. */
    private Runnable end(UUID sessionId, Duration ago) {
        return () -> jdbcTemplate.update(
                "update metering.metered_sessions set ended_at = ? where session_id = ?",
                Timestamp.from(clock.instant().minus(ago)),
                sessionId);
    }

    private static final SessionMilestones NO_MILESTONES = new SessionMilestones() {
        @Override
        public void settled(UUID sessionId) {}

        @Override
        public void lowOnCredit(UUID sessionId) {}
    };

    private MeteringJobs jobs() {
        return new MeteringJobs(
                sessions,
                new Witnesses(sessions, jdbc),
                settlements,
                new CreditGuard(
                        sessions,
                        context.getBean(SessionControl.class),
                        reservations,
                        settlements,
                        new Costs(sessions, settlements, refunds, jdbc, reservations),
                        NO_MILESTONES,
                        jdbc),
                new Waivers(sessions, charges, jdbc, TestRates.none()),
                reservations,
                sessionId -> {},
                NO_MILESTONES,
                jdbc,
                transactionManager,
                clock,
                new SimpleMeterRegistry(),
                Duration.ofMinutes(15),
                Duration.ofMinutes(5),
                Duration.ZERO);
    }

    private Map<String, Object> wallet(UUID renterId) {
        return jdbcTemplate.queryForMap(
                "select balance_paise, reserved_paise from billing.wallets where user_id = ?", renterId);
    }

    private List<String> ledger(UUID txnId) {
        return jdbcTemplate.queryForList(
                "select account || ':' || direction || ':' || amount_paise from billing.ledger_entries"
                        + " where txn_id = ? order by account",
                String.class,
                txnId);
    }

    @Test
    void oneSettlementChargesTheWindowsMinutesSplitsTheMoneyAndMovesTheHold() {
        var fixture = session(10_000, 7, 100_000);
        minutes(fixture.sessionId(), 0, 20, true, true);

        var charged = settle(fixture, startedAt.plus(Duration.ofMinutes(15)));

        assertThat(charged).isEqualTo(Paise.of(15 * 7));
        var txnId = Settlements.txnId(fixture.sessionId(), 1);
        // 105 paise: the host gets 84 (80%, rounded down), the platform 21.
        assertThat(ledger(txnId))
                .containsExactly("host_payable:credit:84", "platform_revenue:credit:21", "renter_wallet:debit:105");
        assertThat(wallet(fixture.renterId()))
                .containsEntry("balance_paise", 10_000L - 105)
                .as("topped back up to 30 minutes")
                .containsEntry("reserved_paise", 210L);
        assertThat(jdbcTemplate.queryForList(
                        "select reason || ':' || before_paise || '->' || after_paise from billing.reservation_changes"
                                + " where session_id = ? order by created_at, reason desc",
                        String.class,
                        fixture.sessionId()))
                .containsExactly("reserved:0->210", "settled:210->105", "topped_up:105->210");
        assertThat(jdbcTemplate.queryForObject(
                        "select count(*) from metering.usage_minutes where session_id = ? and billed and settlement_txn = ?",
                        Integer.class,
                        fixture.sessionId(),
                        txnId))
                .isEqualTo(15);
    }

    @Test
    void aWindowAlreadySettledChargesNothingAndACrashMidSettlementLeavesNoTrace() {
        var fixture = session(10_000, 2, 100_000);
        minutes(fixture.sessionId(), 0, 10, true, true);

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    settlements.settle(metered(fixture), null, clock.instant());
                    throw new IllegalStateException("the instance died here");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ledger(Settlements.txnId(fixture.sessionId(), 1))).isEmpty();

        assertThat(settle(fixture, null)).isEqualTo(Paise.of(20));
        assertThat(settle(fixture, null)).isEqualTo(Paise.ZERO);
        assertThat(ledger(Settlements.txnId(fixture.sessionId(), 1))).hasSize(3);
        assertThat(wallet(fixture.renterId())).containsEntry("balance_paise", 10_000L - 20);
    }

    /** The instances share the running sessions (ADR 0065); what has ended is never left to wait for its turn. */
    @Test
    void aRunningSessionAnotherInstanceHasJustGoneOverWaitsButOneThatHasEndedIsSettled() {
        var fixture = session(10_000, 2, 100_000);
        jdbcTemplate.update(
                "update metering.metered_sessions set turn_at = ? where session_id = ?",
                Timestamp.from(clock.instant().plus(Duration.ofHours(1))),
                fixture.sessionId());
        minutes(fixture.sessionId(), 0, 10, true, true);
        var jobs = jobs();

        turn(jobs, fixture.sessionId());
        assertThat(settledPaise(fixture)).isZero();

        turn(jobs, fixture.sessionId(), end(fixture.sessionId(), Duration.ZERO));
        assertThat(settledPaise(fixture)).isEqualTo(20);
    }

    @Test
    void aRunningSessionHasItsTurnWellInsideItsLeaseHoweverItsSet() {
        assertThat(MeteringJobs.turn(Duration.ofSeconds(15), Duration.ofMinutes(2)))
                .isEqualTo(Duration.ofSeconds(15));
        assertThat(MeteringJobs.turn(Duration.ofHours(1), Duration.ofMinutes(2)))
                .isEqualTo(Duration.ofSeconds(15));
        assertThat(MeteringJobs.turn(Duration.ofSeconds(15), Duration.ofSeconds(10)))
                .isEqualTo(Duration.ofMillis(1250));
    }

    @Test
    void aSessionThatCantBeMeteredDoesntHoldUpTheOthers() {
        var poison = UUID.randomUUID();
        var next = UUID.randomUUID();
        var seen = new ArrayList<UUID>();
        var meters = new SimpleMeterRegistry();
        var jobs =
                new MeteringJobs(
                        sessions,
                        null,
                        null,
                        null,
                        null,
                        null,
                        sessionId -> {},
                        NO_MILESTONES,
                        jdbc,
                        transactionManager,
                        clock,
                        meters,
                        Duration.ofMinutes(15),
                        Duration.ofMinutes(5),
                        Duration.ZERO) {
                    @Override
                    void meter(UUID sessionId) {
                        seen.add(sessionId);
                        if (sessionId.equals(poison)) {
                            throw new IllegalStateException("this one's figures don't add up");
                        }
                    }
                };

        jobs.turns(List.of(poison, next));

        assertThat(seen).containsExactly(poison, next);
        assertThat(meters.timer("metering.turns", "outcome", "failed").count()).isOne();
        assertThat(meters.timer("metering.turns", "outcome", "ok").count()).isOne();
    }

    private long settledPaise(Fixture fixture) {
        return jdbcTemplate.queryForObject(
                "select coalesce(sum(amount_paise), 0) from metering.settlements where session_id = ?",
                Long.class,
                fixture.sessionId());
    }

    @Test
    void twoSettlersAtOnceSettleOnce() throws Exception {
        var fixture = session(10_000, 2, 100_000);
        minutes(fixture.sessionId(), 0, 10, true, true);
        var jobs = jobs();
        var barrier = new CyclicBarrier(2);
        Runnable settler = () -> {
            try {
                barrier.await();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            turn(jobs, fixture.sessionId());
        };

        CompletableFuture.allOf(CompletableFuture.runAsync(settler), CompletableFuture.runAsync(settler))
                .get();

        // 40 minutes in: windows 1 and 2 have ended; 10 minutes, all in window 1, settled once: a turn after adds
        // nothing.
        turn(jobs, fixture.sessionId());
        assertThat(settledPaise(fixture)).isEqualTo(20L);
        assertThat(wallet(fixture.renterId())).containsEntry("balance_paise", 10_000L - 20);
    }

    @Test
    void minutesWithOneWitnessAreNeverCharged() {
        var fixture = session(10_000, 2, 100_000);
        minutes(fixture.sessionId(), 0, 3, true, false);
        minutes(fixture.sessionId(), 3, 3, false, true);
        minutes(fixture.sessionId(), 6, 2, true, true);

        assertThat(settle(fixture, null)).isEqualTo(Paise.of(4));
    }

    @Test
    void theSpendingCapStopsTheClaimAndTheRestIsNotCharged() {
        var fixture = session(10_000, 2, 6);
        minutes(fixture.sessionId(), 0, 5, true, true);

        assertThat(settle(fixture, null)).isEqualTo(Paise.of(6));
        assertThat(settle(fixture, null)).isEqualTo(Paise.ZERO);
        assertThat(wallet(fixture.renterId()))
                .containsEntry("balance_paise", 10_000L - 6)
                .as("nothing left of the cap to hold")
                .containsEntry("reserved_paise", 0L);
    }

    @Test
    void neverMoreThanTheHoldPlusTheBalanceSoTheWalletNeverGoesNegative() {
        var fixture = session(50, 2, 100_000);
        minutes(fixture.sessionId(), 0, 40, true, true);

        assertThat(settle(fixture, null)).isEqualTo(Paise.of(50));
        assertThat(wallet(fixture.renterId()))
                .containsEntry("balance_paise", 0L)
                .containsEntry("reserved_paise", 0L);
    }

    @Test
    void theHostsShareIsRoundedDownAndThePlatformKeepsTheRest() {
        assertThat(SessionCharges.split(Paise.of(7), 20))
                .isEqualTo(new SessionCharges.Split(Paise.of(7), Paise.of(5), Paise.of(2)));
        assertThat(SessionCharges.split(Paise.of(1200), 20))
                .isEqualTo(new SessionCharges.Split(Paise.of(1200), Paise.of(960), Paise.of(240)));
        assertThat(SessionCharges.split(Paise.of(6), 20))
                .isEqualTo(new SessionCharges.Split(Paise.of(6), Paise.of(4), Paise.of(2)));
        assertThat(SessionCharges.split(Paise.of(1), 20))
                .isEqualTo(new SessionCharges.Split(Paise.of(1), Paise.ZERO, Paise.of(1)));
        assertThat(SessionCharges.split(Paise.of(7), 15))
                .isEqualTo(new SessionCharges.Split(Paise.of(7), Paise.of(5), Paise.of(2)));
        assertThat(SessionCharges.split(Paise.of(99), 25))
                .isEqualTo(new SessionCharges.Split(Paise.of(99), Paise.of(74), Paise.of(25)));
        assertThat(SessionCharges.split(Paise.of(10), 0))
                .isEqualTo(new SessionCharges.Split(Paise.of(10), Paise.of(10), Paise.ZERO));
    }

    @Test
    void aSessionFarBehindCatchesUpAFewWindowsATurn() {
        var fixture = session(10_000, 2, 100_000);
        var behind = clock.instant().truncatedTo(ChronoUnit.MILLIS).minus(Duration.ofDays(30));
        jdbcTemplate.update(
                "update metering.metered_sessions set next_window_at = ? where session_id = ?",
                Timestamp.from(behind),
                fixture.sessionId());
        var jobs = jobs();

        long started = System.nanoTime();
        turn(jobs, fixture.sessionId());
        var took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(jdbcTemplate
                        .queryForObject(
                                "select next_window_at from metering.metered_sessions where session_id = ?",
                                Timestamp.class,
                                fixture.sessionId())
                        .toInstant())
                .as("30 days behind, it moves on %d windows, not 2,880", MeteringJobs.WINDOWS_PER_TURN)
                .isEqualTo(behind.plus(Duration.ofMinutes(15).multipliedBy(MeteringJobs.WINDOWS_PER_TURN)));
        assertThat(took).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void anEndedSessionFarBehindStillClosesInOneTurn() {
        var fixture = session(10_000, 2, 100_000);
        minutes(fixture.sessionId(), 0, 3, true, true);
        jdbcTemplate.update(
                "update metering.metered_sessions set next_window_at = ? where session_id = ?",
                Timestamp.from(clock.instant().minus(Duration.ofDays(30))),
                fixture.sessionId());
        var jobs = jobs();

        turn(jobs, fixture.sessionId(), end(fixture.sessionId(), Duration.ofMinutes(6)));

        assertThat(jdbcTemplate.queryForObject(
                        "select closed_at is not null from metering.metered_sessions where session_id = ?",
                        Boolean.class,
                        fixture.sessionId()))
                .isTrue();
        assertThat(wallet(fixture.renterId()))
                .containsEntry("balance_paise", 10_000L - 6)
                .containsEntry("reserved_paise", 0L);
    }

    @Test
    void closingSettlesWhatsLeftReviewsTheRestAndReleasesTheHold() {
        var fixture = session(10_000, 2, 100_000);
        minutes(fixture.sessionId(), 0, 3, true, true);
        minutes(fixture.sessionId(), 3, 1, true, false);
        jdbcTemplate.update(
                "update metering.metered_sessions set next_window_at = ? where session_id = ?",
                Timestamp.from(clock.instant().plus(Duration.ofHours(1))),
                fixture.sessionId());
        var jobs = jobs();

        turn(jobs, fixture.sessionId(), end(fixture.sessionId(), Duration.ofMinutes(6)));

        assertThat(wallet(fixture.renterId()))
                .containsEntry("balance_paise", 10_000L - 6)
                .containsEntry("reserved_paise", 0L);
        assertThat(jdbcTemplate.queryForList(
                        "select minute_index || ':' || reason from metering.review_minutes where session_id = ?",
                        String.class,
                        fixture.sessionId()))
                .containsExactly("3:agent_only");
        assertThat(jdbcTemplate.queryForObject(
                        "select closed_at is not null from metering.metered_sessions where session_id = ?",
                        Boolean.class,
                        fixture.sessionId()))
                .isTrue();
    }
}
