package com.idleo.controlplane.metering.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestRates;
import com.idleo.controlplane.TestTime;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionCharges;
import com.idleo.controlplane.billing.SessionRefunds;
import com.idleo.controlplane.billing.internal.TestCredit;
import com.idleo.controlplane.billing.internal.TestExchangeRates;
import com.idleo.controlplane.sessions.MeteredSessions;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Which side gets the odd paisa (ADR 0098), over random prices, lengths, windows, moves, waivers and refunds, in rupees
 * and in dollars: every transaction's shares add up to the charge, a laptop's rounding is carried from job to job so it
 * never loses a whole minor unit, a full refund leaves nobody with anything and a repeat changes nothing.
 */
@ControlPlaneTest
class RoundingTests {

    private static final Duration MINUTE = Duration.ofMinutes(1);
    /** A laptop's share, in the units it's carried in, of a minute at one minor unit an hour: 80 percent of a sixtieth. */
    private static final long HOSTS = 80;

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

    @Autowired
    SessionRefunds refunds;

    private final FakeMeteredSessions sessions = new FakeMeteredSessions();
    private final KeptFromTheTick kept = new KeptFromTheTick();
    private Settlements settlements;
    private Waivers waivers;
    private Instant startedAt;

    @BeforeEach
    void setUp() {
        startedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS).minus(Duration.ofMinutes(300));
        TestExchangeRates.keep(context);
        settlements = new Settlements(sessions, charges, reservations, jdbc);
        waivers = new Waivers(sessions, charges, jdbc, TestRates.none());
    }

    @AfterEach
    void closeWhatsLeft() {
        kept.close(jdbcTemplate, clock);
    }

    private record Job(UUID sessionId, UUID renterId) {}

    private UUID renter(String currency) throws Exception {
        var renterId = TestUsers.signUp(mvc).id();
        jdbcTemplate.update("update identity.users set currency = ? where id = ?", currency, renterId);
        TestCredit.grant(context, renterId, currency.equals("INR") ? 400_000 : 4_000);
        return renterId;
    }

    /** A session on {@code host} at {@code perHour}, with {@code minutes} minutes seen by both witnesses. */
    private Job job(UUID renterId, UUID host, HourlyPrice price, int minutes) {
        var sessionId = UUID.randomUUID();
        var currency = price.currency().getCurrencyCode();
        var cap = Money.of(1_000_000, currency);
        sessions.put(
                new MeteredSessions.Session(sessionId, renterId, cap, startedAt, 1, host, true),
                new MeteredSessions.Attempt(1, host, price, price, null, 0, startedAt, startedAt, null));
        jdbcTemplate.update(
                "insert into metering.metered_sessions (session_id, renter_id, started_at, max_spend_paise, currency,"
                        + " next_window_at, created_at, turn_at) values (?, ?, ?, ?, ?, ?, ?, "
                        + KeptFromTheTick.TURN_AT + ")",
                sessionId,
                renterId,
                Timestamp.from(startedAt),
                cap.minorUnits(),
                currency,
                Timestamp.from(startedAt.plus(Duration.ofMinutes(15))),
                TestTime.sqlNow());
        tx(() -> assertThat(reservations.reserve(renterId, sessionId, price.forMinutes(1)))
                .isTrue());
        kept.add(sessionId);
        minutes(sessionId, 0, minutes, 1);
        return new Job(sessionId, renterId);
    }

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

    private Settlements.Metered metered(Job job) {
        return jdbc.sql(Settlements.Metered.SELECT)
                .param("sessionId", job.sessionId())
                .query(Settlements.Metered::of)
                .single();
    }

    /** Every 15-minute window of a job of {@code minutes}, then what's left. */
    private void settle(Job job, int minutes) {
        for (int end = 15; end < minutes; end += 15) {
            settle(job, startedAt.plus(Duration.ofMinutes(end)));
        }
        settle(job, (Instant) null);
    }

    private void settle(Job job, @Nullable Instant windowEnd) {
        tx(() -> settlements.settle(metered(job), windowEnd, clock.instant()));
    }

    private void waive(Job job, @Nullable Instant checkpointAt) {
        tx(() -> waivers.waive(job.sessionId(), 1, checkpointAt, clock.instant()));
    }

    private void tx(Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> work.run());
    }

    private long earned(UUID host) {
        return jdbcTemplate.queryForObject(
                "select coalesce(sum(case direction when 'credit' then amount_paise else -amount_paise end), 0)"
                        + " from billing.ledger_entries where account = 'host_payable' and owner_id = ?",
                Long.class,
                host);
    }

    private long carried(UUID host) {
        return jdbcTemplate.queryForObject(
                "select coalesce(sum(units), 0) from billing.host_remainders where host_id = ?", Long.class, host);
    }

    /** The session's entries, renter's debits against everyone else's credits: zero when the shares add up. */
    private long unshared(Job job) {
        return jdbcTemplate.queryForObject(
                "select coalesce(sum(case direction when 'credit' then amount_paise else -amount_paise end), 0)"
                        + " from billing.ledger_entries where ref_id = ?",
                Long.class,
                job.sessionId());
    }

    /** What anyone still has of the session: each account's net. */
    private List<Long> nets(Job job) {
        return jdbcTemplate.queryForList(
                "select sum(case direction when 'credit' then amount_paise else -amount_paise end) from"
                        + " billing.ledger_entries where ref_id = ? group by account, owner_id"
                        + " having sum(case direction when 'credit' then amount_paise else -amount_paise end) <> 0",
                Long.class,
                job.sessionId());
    }

    private long entries() {
        return jdbcTemplate.queryForObject("select count(*) from billing.ledger_entries", Long.class);
    }

    @Test
    void aMonthOfOneMinuteJobsLosesTheLaptopNothing() throws Exception {
        var renter = renter("INR");
        var host = UUID.randomUUID();
        // ₹2.40 an hour: 4 paise a minute, of which 3.2 is the laptop's.
        var price = HourlyPrice.of(240, "INR");

        var first = job(renter, host, price, 1);
        settle(first, 1);
        assertThat(earned(host)).isEqualTo(3);
        assertThat(unshared(first)).isZero();

        for (int i = 1; i < 100; i++) {
            settle(job(renter, host, price, 1), 1);
        }

        assertThat(earned(host))
                .as("320 paise, where rounding each job down paid 300")
                .isEqualTo(320);
        assertThat(carried(host)).isZero();
    }

    @ParameterizedTest
    @CsvSource({"INR, 1", "INR, 2", "USD, 3"})
    void overRandomJobsTheSharesAddUpAndTheLaptopNeverLosesAWholeUnit(String currency, long seed) throws Exception {
        var random = new Random(seed);
        var renter = renter(currency);
        var host = UUID.randomUUID();
        var price = HourlyPrice.of(1 + random.nextInt(currency.equals("INR") ? 3_000 : 40), currency);
        long minutes = 0;
        for (int i = 0; i < 12; i++) {
            // Short jobs, and ones stopped part way through a second or third window.
            int length = random.nextBoolean() ? 1 + random.nextInt(3) : 1 + random.nextInt(40);
            var job = job(renter, host, price, length);
            settle(job, length);
            minutes += length;
            assertThat(unshared(job)).isZero();
            long entries = entries();
            long carried = carried(host);
            settle(job, length);
            assertThat(entries()).as("settling again").isEqualTo(entries);
            assertThat(carried(host)).isEqualTo(carried);
        }
        assertThat(earned(host) * 6_000 + carried(host)).isEqualTo(price.sixtieths(minutes) * HOSTS);
        assertThat(carried(host)).isBetween(0L, 5_999L);
    }

    @ParameterizedTest
    @CsvSource({"INR, 4", "INR, 5", "USD, 6"})
    void movesWaiversAndRefundsNeverLeaveAnyoneWithMoreThanTheyShould(String currency, long seed) throws Exception {
        var random = new Random(seed);
        var renter = renter(currency);
        var host = UUID.randomUUID();
        var price = HourlyPrice.of(61 + random.nextInt(currency.equals("INR") ? 3_000 : 40), currency);
        var jobs = new ArrayList<Job>();
        for (int i = 0; i < 10; i++) {
            int length = 1 + random.nextInt(35);
            var job = job(renter, host, price, length);
            settle(job, startedAt.plus(Duration.ofMinutes(random.nextInt(length + 1))));
            jobs.add(job);
            if (i % 3 == 0) {
                // Moved: the minutes after a checkpoint are lost with the laptop, settled or not.
                var other = UUID.randomUUID();
                var checkpoint = startedAt.plus(Duration.ofSeconds(random.nextInt(length * 60)));
                sessions.put(
                        sessions.sessions.get(job.sessionId()),
                        new MeteredSessions.Attempt(
                                1,
                                host,
                                price,
                                price,
                                null,
                                0,
                                startedAt,
                                startedAt,
                                startedAt.plus(Duration.ofMinutes(length))),
                        new MeteredSessions.Attempt(
                                2,
                                other,
                                price,
                                price,
                                null,
                                length + 1,
                                startedAt.plus(Duration.ofMinutes(length + 1)),
                                startedAt.plus(Duration.ofMinutes(length + 1)),
                                null));
                waive(job, checkpoint);
                long entries = entries();
                long carried = carried(host);
                waive(job, checkpoint);
                assertThat(entries()).as("waiving again").isEqualTo(entries);
                assertThat(carried(host)).isEqualTo(carried);
                minutes(job.sessionId(), length + 1, 1 + random.nextInt(20), 2);
                settle(job, (Instant) null);
                assertThat(earned(other) * 6_000 + carried(other)).isNotNegative();
            } else {
                settle(job, (Instant) null);
            }
            assertThat(unshared(job)).isZero();
        }
        // Every job given back in full, one half first: whatever rounding did on the way, nothing is left with anyone.
        for (var job : jobs) {
            var paid = refunds.paid(job.sessionId()).renterPaid();
            if (!paid.isPositive()) {
                continue;
            }
            var half = paid.withMinorUnits(paid.minorUnits() / 2);
            var first = UUID.randomUUID();
            if (half.isPositive()) {
                tx(() -> refunds.refund(job.sessionId(), renter, first, half));
                long entries = entries();
                tx(() -> refunds.refund(job.sessionId(), renter, first, half));
                assertThat(entries()).as("refunding again").isEqualTo(entries);
            }
            tx(() -> refunds.refund(job.sessionId(), renter, UUID.randomUUID(), paid.minus(half.orNone())));
            assertThat(unshared(job)).isZero();
            // The refund is new free credit of the renter's; nobody else keeps anything of the session.
            assertThat(nets(job)).allSatisfy(net -> assertThat(net).isZero());
        }
        assertThat(earned(host)).isZero();
    }

    @Test
    void aLaptopWhoseEveryMinuteIsLostIsDueNothingNotEvenAFraction() throws Exception {
        var renter = renter("INR");
        var host = UUID.randomUUID();
        var price = HourlyPrice.of(247, "INR");
        var jobs = new ArrayList<Job>();
        for (int i = 0; i < 20; i++) {
            var job = job(renter, host, price, 1 + i % 4);
            settle(job, (Instant) null);
            jobs.add(job);
        }
        jobs.forEach(job -> waive(job, null));

        assertThat(earned(host)).isZero();
        assertThat(carried(host)).isZero();
        jobs.forEach(job -> assertThat(nets(job)).isEmpty());
    }
}
