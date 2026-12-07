package com.idleo.controlplane.metering.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Money;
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
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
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

/** A renter in one currency and a host in another (ADR 0066): what's charged, earned, kept and given back. */
@ControlPlaneTest
class CrossCurrencySettlementTests {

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
    ExchangeRates rates;

    @Autowired
    AccountProfiles profiles;

    private final FakeMeteredSessions sessions = new FakeMeteredSessions();
    private final Instant startedAt =
            Instant.now().truncatedTo(ChronoUnit.MILLIS).minus(Duration.ofMinutes(200));
    private Settlements settlements;

    @BeforeEach
    void setUp() {
        TestExchangeRates.keep(context);
        settlements = new Settlements(sessions, charges, reservations, jdbc);
    }

    private record Fixture(UUID sessionId, UUID renterId, UUID hostId, HourlyPrice price) {}

    /** A renter paying in {@code currency} on a host in India at ₹19.80 an hour, 33 paise a minute. */
    private Fixture session(String currency, HourlyPrice hostPrice) throws Exception {
        var renterId = TestUsers.signUp(mvc).id();
        jdbcTemplate.update("update identity.users set currency = ? where id = ?", currency, renterId);
        var renter = profiles.of(renterId);
        TestCredit.grant(
                context,
                renterId,
                rates.equivalent(Money.of(100_000, "INR"), renter.currency()).minorUnits());
        var quote = rates.current(renter.currency());
        var price = quote.forRenter(hostPrice);
        var sessionId = UUID.randomUUID();
        var hostId = UUID.randomUUID();
        var maxSpend = rates.equivalent(Money.of(50_000, "INR"), renter.currency());
        sessions.put(
                new MeteredSessions.Session(sessionId, renterId, maxSpend, startedAt, 1, hostId, true),
                new MeteredSessions.Attempt(
                        1,
                        hostId,
                        price,
                        hostPrice,
                        hostPrice.currency().equals(price.currency()) ? null : quote.id(),
                        0,
                        startedAt,
                        startedAt,
                        null));
        jdbcTemplate.update(
                "insert into metering.metered_sessions (session_id, renter_id, started_at, max_spend_paise, currency,"
                        + " next_window_at, created_at) values (?, ?, ?, ?, ?, ?, now())",
                sessionId,
                renterId,
                Timestamp.from(startedAt),
                maxSpend.minorUnits(),
                currency,
                Timestamp.from(startedAt.plus(Duration.ofMinutes(15))));
        tx(() -> assertThat(reservations.reserve(renterId, sessionId, reservations.holdFor(price, maxSpend)))
                .isTrue());
        return new Fixture(sessionId, renterId, hostId, price);
    }

    private void minutes(UUID sessionId, int count) {
        for (int index = 0; index < count; index++) {
            jdbcTemplate.update(
                    "insert into metering.usage_minutes (session_id, minute_index, minute_at, agent_reported,"
                            + " agent_attempt, gpu_seconds, lease_alive, lease_checked, lease_attempt)"
                            + " values (?, ?, ?, true, 1, 60, true, true, 1)",
                    sessionId,
                    index,
                    Timestamp.from(startedAt.plus(Duration.ofMinutes(index))));
        }
    }

    private Money settle(Fixture fixture, Instant windowEnd) {
        return new TransactionTemplate(transactionManager)
                .execute(status -> settlements.settle(
                        jdbc.sql(Settlements.Metered.SELECT)
                                .param("sessionId", fixture.sessionId())
                                .query(Settlements.Metered::of)
                                .single(),
                        windowEnd,
                        Instant.now()));
    }

    private void tx(Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> work.run());
    }

    /** Each account's net for the session, credits less debits, as "account currency". */
    private Map<String, Long> nets(Fixture fixture) {
        var nets = new HashMap<String, Long>();
        jdbcTemplate.query(
                "select case when account in ('renter_wallet', 'renter_purchased') then 'renter' else account end"
                        + " || ' ' || currency as what,"
                        + " sum(case direction when 'credit' then amount_paise else -amount_paise end) as net"
                        + " from billing.ledger_entries where ref_id = ? group by 1",
                rs -> {
                    nets.put(rs.getString("what"), rs.getLong("net"));
                },
                fixture.sessionId());
        nets.values().removeIf(net -> net == 0);
        return nets;
    }

    private void checksHold(Fixture fixture) {
        assertThat(jdbcTemplate.queryForList(
                        "select f.check_number from billing.ledger_check_findings() f where f.subject in"
                                + " (select txn_id from billing.ledger_entries where ref_id = ?) or f.subject in (?, ?)",
                        Integer.class,
                        fixture.sessionId(),
                        fixture.renterId(),
                        fixture.sessionId()))
                .as("every one of the ledger's checks, in both currencies")
                .isEmpty();
    }

    @Test
    void anHourIsChargedInDollarsEarnedInRupeesAndBalancedInEach() throws Exception {
        var fixture = session("USD", HourlyPrice.ofPaisePerMinute(33));
        // ₹19.80 an hour is $0.2293 at the reference rate; with 2% it's $0.2339, shown and charged as $0.24.
        assertThat(fixture.price()).isEqualTo(HourlyPrice.of(24, "USD"));
        minutes(fixture.sessionId(), 60);

        assertThat(settle(fixture, null)).isEqualTo(Money.of(24, "USD"));

        assertThat(nets(fixture))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "renter USD", -24L,
                        // 80% of ₹19.80, to the paisa: what a renter in India would have paid them.
                        "host_payable INR", 1_584L,
                        "fx_clearing INR", -1_584L,
                        "fx_clearing USD", 18L,
                        "fx_margin USD", 1L,
                        "platform_revenue USD", 5L));
        checksHold(fixture);
    }

    /** However often it settles, the renter pays the hour's price once and the host earns its share once. */
    @ParameterizedTest
    @CsvSource({"USD, 1", "USD, 7", "USD, 15", "JPY, 1", "JPY, 15", "BHD, 1", "EUR, 4", "INR, 1", "INR, 15"})
    void roundingIsNeverPaidTwice(String currency, int window) throws Exception {
        var hostPrice = HourlyPrice.ofPaisePerMinute(33);
        var fixture = session(currency, hostPrice);
        minutes(fixture.sessionId(), 120);

        for (int until = window; until < 120 + window; until += window) {
            settle(fixture, startedAt.plus(Duration.ofMinutes(Math.min(until, 120))));
        }

        var nets = nets(fixture);
        assertThat(nets.get("renter " + currency))
                .as("two hours at the price they saw")
                .isEqualTo(-2 * fixture.price().perHour().minorUnits());
        assertThat(nets.get("host_payable INR"))
                .as("two hours of the host's share, less at most what the last charge left below a minor unit")
                .isBetween(2 * 1_584L - 120, 2 * 1_584L);
        assertThat(nets.getOrDefault("platform_revenue " + currency, 0L)).isNotNegative();
        checksHold(fixture);
    }

    @Test
    void refundingItAllLeavesNobodyWithAnything() throws Exception {
        var fixture = session("USD", HourlyPrice.ofPaisePerMinute(33));
        minutes(fixture.sessionId(), 60);
        settle(fixture, null);

        // A part first, then the rest: each converts back at the rate the booking locked.
        tx(() -> refunds.refund(fixture.sessionId(), fixture.renterId(), UUID.randomUUID(), Money.of(11, "USD")));
        checksHold(fixture);
        tx(() -> refunds.refund(fixture.sessionId(), fixture.renterId(), UUID.randomUUID(), Money.of(13, "USD")));

        assertThat(refunds.paid(fixture.sessionId()).renterPaid()).isEqualTo(Money.of(0, "USD"));
        assertThat(nets(fixture)).doesNotContainKeys("renter USD", "host_payable INR", "fx_clearing INR");
        checksHold(fixture);
    }
}
