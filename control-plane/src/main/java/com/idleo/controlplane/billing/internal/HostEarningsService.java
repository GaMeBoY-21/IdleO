package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.billing.EarningDetails;
import com.idleo.controlplane.billing.HostEarnings;
import com.idleo.controlplane.billing.Paydays;
import com.idleo.controlplane.billing.SessionCharges;
import com.idleo.controlplane.billing.StripeApi;
import com.idleo.controlplane.hosts.HostOwners;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** A host's earnings by session, summed from its {@code host_payable} ledger entries (ADR 0023). */
@Service
class HostEarningsService implements HostEarnings {

    private final JdbcClient jdbc;
    private final SessionCharges charges;
    private final OwnerEarningsQueries queries;
    private final EarningDetails details;
    private final Clock clock;
    private final HostOwners owners;
    private final AccountProfiles profiles;
    private final Paydays paydays;
    private final boolean razorpayxRunning;
    private final StripeApi stripe;

    HostEarningsService(
            JdbcClient jdbc,
            SessionCharges charges,
            OwnerEarningsQueries queries,
            EarningDetails details,
            Clock clock,
            HostOwners owners,
            AccountProfiles profiles,
            Paydays paydays,
            StripeApi stripe,
            @Value("${payouts.razorpayx.key-id:}") String razorpayKeyId,
            @Value("${payouts.razorpayx.key-secret:}") String razorpayKeySecret,
            @Value("${payouts.razorpayx.account-number:}") String razorpayAccount) {
        this.jdbc = jdbc;
        this.charges = charges;
        this.queries = queries;
        this.details = details;
        this.clock = clock;
        this.owners = owners;
        this.profiles = profiles;
        this.paydays = paydays;
        this.stripe = stripe;
        // The same test as the payouts module's: payouts run once a key, its secret and the account to pay from are
        // set.
        this.razorpayxRunning = !razorpayKeyId.isBlank() && !razorpayKeySecret.isBlank() && !razorpayAccount.isBlank();
    }

    @Override
    public Lately earnedLately(UUID hostId) {
        var zone = zoneOf(hostId);
        var now = Instant.now(clock);
        var today = now.atZone(zone).toLocalDate();
        var periods = Periods.of(now, zone);
        return queries.lately(
                hostId,
                today.atStartOfDay(zone).toInstant(),
                periods.weekStart(),
                periods.monthStart(),
                today.plusDays(1).atStartOfDay(zone).toInstant());
    }

    /** Its owner's days and weeks, as Earnings shows them (ADR 0066). */
    private ZoneId zoneOf(UUID hostId) {
        var owner = owners.ownersOf(java.util.Set.of(hostId)).get(hostId);
        return owner == null ? AccountProfile.INDIA.zone() : profiles.of(owner).zone();
    }

    /** The week (Monday 00:00) and month (the 1st, 00:00) that contain a moment where the owner is, as instants. */
    record Periods(Instant weekStart, Instant weekEnd, Instant monthStart, Instant monthEnd) {

        static Periods of(Instant now, ZoneId zone) {
            var today = now.atZone(zone).toLocalDate();
            var week = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            var month = today.withDayOfMonth(1);
            return new Periods(
                    week.atStartOfDay(zone).toInstant(),
                    week.plusDays(7).atStartOfDay(zone).toInstant(),
                    month.atStartOfDay(zone).toInstant(),
                    month.plusMonths(1).atStartOfDay(zone).toInstant());
        }
    }

    @Override
    public Optional<Payout> lastPayout(UUID hostId) {
        // A payout debits the host's payable account for what it took, in the payout's own transaction.
        return jdbc.sql("""
                        select created_at, amount_paise from billing.ledger_entries
                        where account = :account and owner_id = :hostId and ref_type = :ref and direction = 'debit'
                        order by created_at desc limit 1
                        """)
                .param("account", Account.HOST_PAYABLE.dbValue)
                .param("hostId", hostId)
                .param("ref", HostPayoutService.PAYOUT_REF)
                .query((rs, n) -> new Payout(rs.getTimestamp("created_at").toInstant(), rs.getLong("amount_paise")))
                .optional();
    }

    @Override
    public Optional<LocalDate> nextPayoutOn(UUID hostId) {
        var owner = owners.ownerOf(hostId).map(profiles::of).orElse(AccountProfile.INDIA);
        if (owner.inIndia() ? !razorpayxRunning : !stripe.enabled()) {
            return Optional.empty();
        }
        return Optional.of(LocalDate.ofInstant(paydays.next(Instant.now(clock), owner.zone()), owner.zone()));
    }

    @Override
    public Map<UUID, Earned> bySession(UUID hostId, Collection<UUID> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        var earned = new HashMap<UUID, Earned>();
        jdbc.sql("""
                        select ref_id,
                               coalesce(sum(amount_paise) filter (where direction = 'credit'), 0) as credited,
                               coalesce(sum(amount_paise) filter (where direction = 'debit'), 0) as given_back
                        from billing.ledger_entries
                        where account = :account and owner_id = :hostId and ref_id in (:sessionIds)
                        group by ref_id
                        """)
                .param("account", Account.HOST_PAYABLE.dbValue)
                .param("hostId", hostId)
                .param("sessionIds", sessionIds)
                .query(rs -> {
                    earned.put(
                            rs.getObject("ref_id", UUID.class),
                            new Earned(rs.getLong("credited"), rs.getLong("given_back")));
                });
        return earned;
    }

    @Override
    public Map<UUID, Split> splits(UUID hostId, Collection<UUID> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        var charged = details.charged(hostId, sessionIds);
        var splits = new HashMap<UUID, Split>();
        jdbc.sql("""
                        select ref_id,
                               coalesce(sum(case direction when 'credit' then amount_paise else -amount_paise end)
                                   filter (where ref_type <> :report), 0) as share,
                               coalesce(sum(amount_paise) filter (where ref_type = :report and direction = 'debit'), 0)
                                   as refunded
                        from billing.ledger_entries
                        where account = :account and owner_id = :hostId and ref_id in (:sessionIds)
                        group by ref_id
                        """)
                .param("report", SessionRefundService.REFUND_REF)
                .param("account", Account.HOST_PAYABLE.dbValue)
                .param("hostId", hostId)
                .param("sessionIds", sessionIds)
                .query(rs -> {
                    var session = rs.getObject("ref_id", UUID.class);
                    var paid = charged.get(session);
                    if (paid != null) {
                        splits.put(session, new Split(paid, paid - rs.getLong("share"), rs.getLong("refunded")));
                    }
                });
        // A charge so small that all of the host's part was carried to its next one.
        charged.forEach((session, paid) -> splits.putIfAbsent(session, new Split(paid, paid, 0)));
        return splits;
    }

    @Override
    public String currencyOf(UUID hostId) {
        return owners.ownerOf(hostId)
                .map(profiles::of)
                .orElse(AccountProfile.INDIA)
                .currencyCode();
    }

    @Override
    public long shareOf(long charged, HourlyPrice price, HourlyPrice hostPrice) {
        long worth = Math.multiplyExact(charged, hostPrice.perHour().minorUnits())
                / price.perHour().minorUnits();
        return SessionCharges.split(hostPrice.perHour().withMinorUnits(worth), charges.commissionPercent())
                .hostShare()
                .minorUnits();
    }
}
