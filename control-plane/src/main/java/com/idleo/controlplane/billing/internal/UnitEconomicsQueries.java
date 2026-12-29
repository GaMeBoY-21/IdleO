package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Standby;
import com.idleo.controlplane.billing.CostMeter;
import com.idleo.controlplane.billing.EarningDetails;
import com.idleo.controlplane.hosts.HostGpus;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What the profit report (ADR 0100) is made of: the sessions charged in a period, each with every ledger entry that names
 * it, whenever posted; what each module's meter counted; and the prices. All from the standby.
 */
@Component
class UnitEconomicsQueries {

    private static final List<String> SESSION_REFS =
            List.of(SessionChargeService.CHARGE_REF, SessionChargeService.REFUND_REF, SessionRefundService.REFUND_REF);
    private static final String RUPEES = "INR";

    private final JdbcClient jdbc;
    private final EarningDetails details;
    private final HostGpus gpus;
    private final List<CostMeter> meters;

    UnitEconomicsQueries(@Standby JdbcClient jdbc, EarningDetails details, HostGpus gpus, List<CostMeter> meters) {
        this.jdbc = jdbc;
        this.details = details;
        this.gpus = gpus;
        this.meters = meters;
    }

    /** A cost that no session pays: how many, and what they came to. */
    record PeriodCost(String price, long count, long paise) {}

    /**
     * @param otherCurrencySessions sessions paid or earned in another currency, which the report leaves out
     * @param feeMetered the payment fee's rate comes from what the provider settled, not the price typed
     */
    record Figures(
            UnitEconomics.Report report,
            long otherCurrencySessions,
            List<PeriodCost> periodCosts,
            @Nullable YearMonth fixedMonth,
            List<CostBook.FixedCost> fixed,
            List<CostBook.Assumption> prices,
            boolean feeMetered) {}

    private record Entry(
            UUID session,
            UUID txn,
            String ref,
            Account account,
            @Nullable UUID owner,
            boolean credit,
            long amount,
            String currency) {

        long net() {
            return credit ? amount : -amount;
        }
    }

    /** The report for the days from {@code from} to {@code to} in India, {@code to} included. */
    Figures of(LocalDate from, LocalDate to) {
        var start = from.atStartOfDay(Periods.INDIA).toInstant();
        var end = to.plusDays(1).atStartOfDay(Periods.INDIA).toInstant();
        var bySession = new LinkedHashMap<UUID, List<Entry>>();
        entries(start, end)
                .forEach(entry -> bySession
                        .computeIfAbsent(entry.session(), id -> new ArrayList<>())
                        .add(entry));
        var rupees = new LinkedHashMap<UUID, List<Entry>>();
        bySession.forEach((session, entries) -> {
            if (entries.stream()
                    .allMatch(entry -> entry.currency().equals(RUPEES) && entry.account() != Account.FX_CLEARING)) {
                rupees.put(session, entries);
            }
        });
        var prices = CostBook.prices(jdbc);
        var unit = new HashMap<String, Long>();
        prices.forEach(price -> unit.put(price.price(), price.value()));
        var metered = feeRate(end);
        var report = UnitEconomics.of(
                sessions(rupees),
                new UnitEconomics.Prices(
                        unit.getOrDefault("storage-gb-month", 0L),
                        unit.getOrDefault("storage-million-writes", 0L),
                        unit.getOrDefault("email-thousand", 0L),
                        metered != null ? metered : unit.getOrDefault("payment-fee-bps", 0L),
                        metered != null ? 0 : unit.getOrDefault("payment-fee-gst-bps", 0L)));
        var counts = new LinkedHashMap<String, Long>();
        meters.forEach(meter -> meter.between(start, end)
                .forEach(counted -> counts.merge(counted.price(), counted.count(), Long::sum)));
        var costs = UnitEconomics.countedCost(counts, unit);
        var month = CostBook.latestMonth(jdbc, YearMonth.from(to));
        return new Figures(
                report,
                bySession.size() - rupees.size(),
                counts.entrySet().stream()
                        .map(count -> new PeriodCost(count.getKey(), count.getValue(), costs.get(count.getKey())))
                        .toList(),
                month,
                month == null ? List.of() : CostBook.fixedIn(jdbc, month),
                prices,
                metered != null);
    }

    private List<Entry> entries(Instant start, Instant end) {
        return jdbc.sql("""
                        select ref_id, txn_id, ref_type, account, owner_id, direction, amount_paise, currency
                        from billing.ledger_entries
                        where ref_type in (:refs) and ref_id in (
                            select ref_id from billing.ledger_entries
                            where account in ('renter_wallet', 'renter_purchased') and ref_type = 'session'
                              and created_at >= :start and created_at < :end)
                        order by ref_id, created_at, id
                        """)
                .param("refs", SESSION_REFS)
                .param("start", Timestamp.from(start))
                .param("end", Timestamp.from(end))
                .query((rs, n) -> new Entry(
                        rs.getObject("ref_id", UUID.class),
                        rs.getObject("txn_id", UUID.class),
                        rs.getString("ref_type"),
                        Account.fromDb(rs.getString("account")),
                        rs.getObject("owner_id", UUID.class),
                        rs.getString("direction").equals("credit"),
                        rs.getLong("amount_paise"),
                        rs.getString("currency")))
                .list();
    }

    private List<UnitEconomics.Session> sessions(Map<UUID, List<Entry>> bySession) {
        var keys = bySession.values().stream()
                .flatMap(List::stream)
                .filter(entry -> entry.account() == Account.HOST_PAYABLE)
                .map(entry -> new EarningDetails.Key(entry.txn(), java.util.Objects.requireNonNull(entry.owner())))
                .distinct()
                .toList();
        var labels = details.of(keys);
        var models = gpus.reportedBy(
                keys.stream().map(EarningDetails.Key::hostId).distinct().toList());
        var usage = new HashMap<UUID, CostMeter.Usage>();
        meters.forEach(meter -> meter.sessions(bySession.keySet())
                .forEach((session, used) -> usage.merge(session, used, CostMeter.Usage::plus)));
        var sessions = new ArrayList<UnitEconomics.Session>(bySession.size());
        bySession.forEach((sessionId, entries) -> {
            var hosts = new LinkedHashMap<UUID, long[]>(); // paise earned, minutes charged
            String service = null;
            long charged = 0;
            long refunded = 0;
            long free = 0;
            long bought = 0;
            long tax = 0;
            var counted = new java.util.HashSet<EarningDetails.Key>();
            for (var entry : entries) {
                boolean refund = !entry.ref().equals(SessionChargeService.CHARGE_REF);
                switch (entry.account()) {
                    case HOST_PAYABLE, PLATFORM_REVENUE, FX_MARGIN -> {
                        charged += entry.net();
                        refunded += refund && !entry.credit() ? entry.amount() : 0;
                        if (entry.account() != Account.HOST_PAYABLE) {
                            break;
                        }
                        var host = java.util.Objects.requireNonNull(entry.owner());
                        var sums = hosts.computeIfAbsent(host, id -> new long[2]);
                        sums[0] += entry.net();
                        var key = new EarningDetails.Key(entry.txn(), host);
                        var label = labels.get(key);
                        if (label != null && counted.add(key)) {
                            service = service == null ? label.serviceName() : service;
                            sums[1] += refund ? -label.minutes() : label.minutes();
                        }
                    }
                    // What a charge drew less what it gave back; a report's refund is new credit, not this unspent.
                    case RENTER_WALLET -> free -= entry.ref().equals(SessionRefundService.REFUND_REF) ? 0 : entry.net();
                    case RENTER_PURCHASED ->
                        bought -= entry.ref().equals(SessionRefundService.REFUND_REF) ? 0 : entry.net();
                    case TAX_CGST, TAX_SGST, TAX_IGST, GST_ON_UNUSED_CREDIT -> tax += entry.net();
                    default -> {}
                }
            }
            var slices = hosts.entrySet().stream()
                    .map(host -> new UnitEconomics.Slice(
                            host.getKey(),
                            models.getOrDefault(host.getKey(), Map.of()).values().stream()
                                    .map(HostGpus.Gpu::model)
                                    .sorted()
                                    .findFirst()
                                    .orElse(null),
                            (int) Math.max(0, host.getValue()[1]),
                            host.getValue()[0]))
                    .toList();
            if (!slices.isEmpty()) {
                sessions.add(new UnitEconomics.Session(
                        sessionId,
                        service,
                        slices,
                        charged,
                        refunded,
                        Math.max(0, free),
                        Math.max(0, bought),
                        tax,
                        usage.getOrDefault(sessionId, CostMeter.Usage.NONE)));
            }
        });
        return sessions;
    }

    /**
     * What Razorpay kept, GST included, of everything it has settled up to {@code end}, in basis points; null until
     * something is settled.
     */
    private @Nullable Long feeRate(Instant end) {
        var sums = new HashMap<String, Long>();
        jdbc.sql("""
                        select account, sum(case direction when 'debit' then amount_paise else -amount_paise end) as net
                        from billing.ledger_entries
                        where account in ('bank', 'gateway_fees', 'gst_input_credit') and ref_type = :ref
                          and currency = 'INR' and created_at < :end
                        group by account
                        """)
                .param("ref", BankSettlements.SETTLEMENT_REF)
                .param("end", Timestamp.from(end))
                .query((rs, n) -> sums.put(rs.getString("account"), rs.getLong("net")))
                .list();
        long kept = sums.getOrDefault("gateway_fees", 0L) + sums.getOrDefault("gst_input_credit", 0L);
        long gross = kept + sums.getOrDefault("bank", 0L);
        return gross > 0 ? kept * 10_000 / gross : null;
    }
}
