package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.identity.AuditTrail;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What our payment providers settle to our bank, against the ledger (ADR 0055, ADR 0066). Every night, and when an admin asks, a
 * day's settlements are fetched from each provider ({@link SettlementSource}) with every item they carried, kept by the
 * provider's ids, so fetching a day again adds nothing twice, and settles what had only not reached us yet. Each item is matched with ours, in its own currency:
 *
 * <ul>
 *   <li>a payment with the top-up it paid, tax and all, and a fee no more than we expect;
 *   <li>a refund with the refund part the provider processed, and one the bank sent back with the part that failed;
 *   <li>what a chargeback took, or gave back, with the chargeback;
 *   <li>a transfer to a host with the ledger's entry that paid them, and one that came back with the entry that undid it;
 *   <li>a settlement the bank sent back with the settlement;
 *   <li>a charge of the provider's own with what we expect of those;
 * </ul>
 *
 * and otherwise it's {@code missing_ours}, {@code amount} or {@code unexpected_fee}. A payment we credited, or a host we paid
 * from the same balance, that no settlement carried {@code billing.settlements.missing-after} later is {@code missing_theirs},
 * until one does. A settlement is matched when every item is, partly when some are, unmatched when none is or its items don't
 * add up to what it settled, which is then an item of its own.
 *
 * <p>A processed settlement is booked once, out of {@code gateway_clearing}: what reached the bank, what went to hosts on the way
 * (to the bank too, since {@code payouts_paid} has already taken it from there), and the provider's fees ({@code
 * gateway_fees}), with GST on Razorpay's ({@code gst_input_credit}). What the provider converted leaves clearing in the currency
 * it was paid in, through {@code fx_clearing} at the provider's own rate. One the bank sends back later is taken out of the bank
 * again.
 *
 * <p>An item that doesn't match is resolved by an approved adjustment that names it, or as a known difference with a
 * reason; one open longer than {@code billing.settlements.stale-after} alerts, and every open one is an inbox item.
 */
@Component
class BankSettlements {

    static final String SETTLEMENT_REF = "settlement";
    static final String RETURNED_REF = "settlement_returned";

    private static final Logger log = LoggerFactory.getLogger(BankSettlements.class);

    private final List<SettlementSource> sources;
    private final Ledger ledger;
    private final Adjustments adjustments;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final AuditTrail audit;
    private final Clock clock;
    private final Duration missingAfter;
    private final Duration staleAfter;
    private final AtomicLong open = new AtomicLong();
    private final AtomicLong stale = new AtomicLong();

    BankSettlements(
            List<SettlementSource> sources,
            Ledger ledger,
            Adjustments adjustments,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            IdGenerator ids,
            AuditTrail audit,
            Clock clock,
            MeterRegistry registry,
            @Value("${billing.settlements.missing-after}") Duration missingAfter,
            @Value("${billing.settlements.stale-after}") Duration staleAfter) {
        this.sources = List.copyOf(sources);
        this.ledger = ledger;
        this.adjustments = adjustments;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.ids = ids;
        this.audit = audit;
        this.clock = clock;
        this.missingAfter = missingAfter;
        this.staleAfter = staleAfter;
        Gauge.builder("billing.settlements.items.open", open, AtomicLong::get)
                .description("Settlement items that don't match the ledger and aren't resolved")
                .register(registry);
        Gauge.builder("billing.settlements.items.stale", stale, AtomicLong::get)
                .description("Open settlement items older than billing.settlements.stale-after")
                .register(registry);
    }

    static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    /**
     * What fetching a day found: its settlements, their items, and how many don't match.
     *
     * @param unread the providers that couldn't be read, each with why
     */
    record Fetched(LocalDate day, int settlements, int items, int open, List<String> unread) {}

    /** Yesterday, once a day. Fetching a day twice adds nothing, so every instance may. */
    @Scheduled(cron = "${billing.settlements.cron}", zone = "${billing.settlements.zone}")
    void nightly() {
        if (enabled().isEmpty()) {
            return;
        }
        // The next night, or an admin's fetch, reads again what couldn't be: nothing is half kept.
        fetch(LocalDate.ofInstant(clock.instant(), Periods.INDIA).minusDays(1))
                .unread()
                .forEach(why -> log.warn("BankSettlements couldn't be fetched: {}", why));
    }

    private List<SettlementSource> enabled() {
        return sources.stream().filter(SettlementSource::enabled).toList();
    }

    /** A day fetched now, for an admin, audited. */
    Fetched fetch(LocalDate day, AuditTrail.Actor actor, String reason) {
        if (enabled().isEmpty()) {
            throw new Refused("no payment provider is configured on this server");
        }
        if (day.isAfter(LocalDate.ofInstant(clock.instant(), Periods.INDIA))) {
            throw new Refused(day + " hasn't happened yet");
        }
        var fetched = fetch(day);
        if (!fetched.unread().isEmpty()) {
            throw new Refused(
                    String.join("; ", fetched.unread()) + ". What else there was is fetched; try again in a minute");
        }
        // Each settlement was kept in a transaction of its own; the audit row that says who fetched has one too.
        transactions.executeWithoutResult(status -> audit.record(new AuditTrail.Entry(
                actor,
                "settlements.fetch",
                "settlement_day",
                day.toString(),
                reason,
                null,
                Map.of("settlements", fetched.settlements(), "open", fetched.open()))));
        return fetched;
    }

    /** One day's settlements and their items, each matched, every processed one booked; then what's missing on theirs. */
    Fetched fetch(LocalDate day) {
        int settlements = 0;
        int items = 0;
        var unread = new ArrayList<String>();
        for (var source : enabled()) {
            List<SettlementSource.Settled> settled;
            try {
                settled = source.settled(day);
            } catch (PaymentProvider.Unreachable | PaymentProvider.Refused e) {
                // The others are still read: one provider's bad night hides nothing of another's.
                unread.add(source.title() + " couldn't be read: " + e.getMessage());
                continue;
            }
            for (var settlement : settled) {
                settlements++;
                items += settlement.items().size();
                transactions.executeWithoutResult(status -> keep(source, settlement));
            }
            transactions.executeWithoutResult(status -> missingTheirs(source));
        }
        count();
        return new Fetched(day, settlements, items, Math.toIntExact(open.get()), List.copyOf(unread));
    }

    private void keep(SettlementSource source, SettlementSource.Settled settlement) {
        jdbc.sql("""
                        insert into billing.settlements
                            (id, provider, currency, amount_paise, fees_paise, tax_paise, transfers_minor, status, utr,
                             settled_at, fetched_at, state, version)
                        values (:id, :provider, :currency, :amount, :fees, :tax, :transfers, :status, :utr, :settledAt, :now,
                                'unmatched', 1)
                        on conflict (id) do update
                            set status = excluded.status, utr = excluded.utr, fetched_at = excluded.fetched_at,
                                fees_paise = excluded.fees_paise, tax_paise = excluded.tax_paise,
                                transfers_minor = excluded.transfers_minor, settled_at = excluded.settled_at,
                                version = billing.settlements.version + 1
                            where billing.settlements.txn_id is null or billing.settlements.status <> excluded.status
                        """)
                .param("id", settlement.id())
                .param("provider", source.by().code())
                .param("currency", settlement.amount().currencyCode())
                .param("amount", settlement.amount().minorUnits())
                .param("fees", settlement.fees())
                .param("tax", settlement.tax())
                .param("transfers", settlement.transfers())
                .param("status", settlement.status())
                .param("utr", settlement.reference())
                .param("settledAt", Timestamp.from(settlement.settledAt()))
                .param("now", now())
                .update();
        for (var item : settlement.items()) {
            keep(source, settlement, item);
        }
        boolean ended =
                settlement.status().equals("processed") || settlement.status().equals("failed");
        if (ended) {
            addsUp(source, settlement);
        }
        state(settlement.id());
        if (ended && !booked(settlement.id(), "txn_id")) {
            book(source, settlement);
        }
        if (settlement.status().equals("failed") && !booked(settlement.id(), "returned_txn_id")) {
            takeBack(settlement);
        }
    }

    private void keep(SettlementSource source, SettlementSource.Settled settlement, SettlementSource.Carried item) {
        var currency = settlement.amount().currencyCode();
        var match = match(source, item, currency);
        insert(
                source,
                settlement.id(),
                item.id(),
                item.what().type,
                currency,
                new long[] {item.credit(), item.debit(), item.fee(), item.tax()},
                item.own(),
                match);
        // One that was missing on theirs is carried now.
        if (item.what() == SettlementSource.What.PAYMENT || item.what() == SettlementSource.What.TRANSFER) {
            jdbc.sql("""
                            update billing.settlement_items
                            set state = 'resolved', resolution = 'settled_later', resolved_by = 'settlement',
                                resolved_at = :now, version = version + 1
                            where settlement_id is null and provider = :provider and type = :type and state = 'open'
                              and (entity_id = :entity or our_id = cast(:ours as uuid))
                            """)
                    .param("now", now())
                    .param("provider", source.by().code())
                    .param("type", item.what().type)
                    .param("entity", item.id())
                    .param("ours", match.id())
                    .update();
        }
    }

    private void insert(
            SettlementSource source,
            @Nullable String settlementId,
            String entityId,
            String type,
            String currency,
            long[] amounts,
            @Nullable Money own,
            Match match) {
        jdbc.sql("""
                        insert into billing.settlement_items
                            (id, settlement_id, provider, currency, entity_id, type, credit_paise, debit_paise, fee_paise,
                             tax_paise, source_minor, source_currency, our_paise, our_id, match, state, found_at, version)
                        values (:id, :settlement, :provider, :currency, :entity, :type, :credit, :debit, :fee, :tax,
                                :own, :ownCurrency, :ours, :ourId, :match, :state, :now, 1)
                        on conflict on constraint settlement_items_once do update
                            set match = excluded.match, state = excluded.state, our_paise = excluded.our_paise,
                                our_id = excluded.our_id, version = billing.settlement_items.version + 1
                            where billing.settlement_items.state = 'open' and excluded.state = 'matched'
                        """)
                .param("id", ids.newId())
                .param("settlement", settlementId)
                .param("provider", source.by().code())
                .param("currency", currency)
                .param("entity", entityId)
                .param("type", type)
                .param("credit", amounts[0])
                .param("debit", amounts[1])
                .param("fee", amounts[2])
                .param("tax", amounts[3])
                .param("own", own == null ? null : own.minorUnits())
                .param("ownCurrency", own == null ? null : own.currencyCode())
                .param("ours", match.ours())
                .param("ourId", match.id())
                .param("match", match.kind())
                .param("state", match.kind().equals("matched") ? "matched" : "open")
                .param("now", now())
                .update();
    }

    private record Match(
            String kind, @Nullable Long ours, @Nullable UUID id) {}

    /** What we have for an item, in the currency it was in. */
    private record Ours(UUID id, Money amount) {}

    private Match match(SettlementSource source, SettlementSource.Carried item, String currency) {
        if (item.what() == SettlementSource.What.FEE) {
            return new Match(source.feeExpected(item, currency) ? "matched" : "unexpected_fee", null, null);
        }
        var ours = item.key() == null
                ? Optional.<Ours>empty()
                : ours(item.what(), item.key(), source.by().code());
        if (ours.isEmpty()) {
            return new Match("missing_ours", null, null);
        }
        var found = ours.get();
        var theirs = item.own() != null ? item.own() : Money.of(Math.max(item.credit(), item.debit()), currency);
        String kind = "matched";
        if (!found.amount().equals(theirs)) {
            kind = "amount";
        } else if (!source.feeExpected(item, currency)) {
            kind = "unexpected_fee";
        }
        return new Match(kind, found.amount().minorUnits(), found.id());
    }

    private Optional<Ours> ours(SettlementSource.What what, String key, String provider) {
        var sql = switch (what) {
            case PAYMENT -> """
                            select id, amount_paise + tax_minor as amount, currency from billing.topups
                            where payment_id = :key and provider = :provider and status = 'paid'""";
            case REFUND -> """
                            select id, amount_paise + tax_minor as amount, currency from billing.refund_parts
                            where razorpay_refund_id = :key and status in ('processed', 'failed')""";
            case REFUND_RETURNED -> """
                            select id, amount_paise + tax_minor as amount, currency from billing.refund_parts
                            where razorpay_refund_id = :key and status = 'failed'""";
            case LOST -> """
                            select id, lost_paise as amount, currency from billing.chargebacks
                            where payment_id = :key and lost_paise > 0""";
            case DISPUTED, DISPUTE_RETURNED ->
                "select id, amount_paise as amount, currency from billing.chargebacks where dispute_id = :key";
            case TRANSFER, TRANSFER_RETURNED ->
                """
                            select ref_id as id, amount_paise as amount, currency from billing.ledger_entries
                            where ref_type = '%s' and ref_id = cast(:key as uuid) and account = 'payouts_paid'""".formatted(
                                what == SettlementSource.What.TRANSFER
                                        ? HostPayoutService.PAID_REF
                                        : HostPayoutService.REVERSED_REF);
            case SETTLEMENT_RETURNED -> """
                            select txn_id as id, amount_paise as amount, currency from billing.settlements
                            where id = :key and status = 'failed'""";
            case FEE, OTHER -> null;
        };
        if (sql == null || (what.ofAHost() && !isId(key))) {
            return Optional.empty();
        }
        var asked = jdbc.sql(sql).param("key", key);
        return (what == SettlementSource.What.PAYMENT ? asked.param("provider", provider) : asked)
                .query((rs, n) -> new Ours(
                        rs.getObject("id", UUID.class), Money.of(rs.getLong("amount"), rs.getString("currency"))))
                .optional();
    }

    private static boolean isId(String text) {
        try {
            UUID.fromString(text);
            return true;
        } catch (IllegalArgumentException notOurs) {
            return false;
        }
    }

    /** What a settlement carried has to come to what it settled: when it doesn't, or nobody can say, a person looks. */
    private void addsUp(SettlementSource source, SettlementSource.Settled settlement) {
        long carried = settlement.items().stream()
                .mapToLong(item -> item.credit() - item.debit() - item.fee() - item.tax())
                .sum();
        long amount = settlement.amount().minorUnits();
        if (carried == amount && settlement.itemised()) {
            return;
        }
        insert(
                source,
                settlement.id(),
                settlement.id(),
                "adjustment",
                settlement.amount().currencyCode(),
                new long[] {Math.max(amount - carried, 0), Math.max(carried - amount, 0), 0, 0},
                null,
                new Match(settlement.itemised() ? "amount" : "missing_ours", null, null));
    }

    /** A settlement's state from its items: what doesn't add up is one of them. */
    private void state(String settlementId) {
        var sums = jdbc.sql("""
                        select count(*) as items, count(*) filter (where state in ('matched', 'resolved')) as agreed,
                               coalesce(bool_or(state = 'open' and entity_id = settlement_id), false) as short
                        from billing.settlement_items where settlement_id = :id
                        """)
                .param("id", settlementId)
                .query((rs, n) ->
                        new long[] {rs.getLong("items"), rs.getLong("agreed"), rs.getBoolean("short") ? 1 : 0})
                .single();
        String state;
        if (sums[1] == 0 || sums[2] == 1) {
            state = "unmatched";
        } else {
            state = sums[1] == sums[0] ? "matched" : "partly";
        }
        jdbc.sql("update billing.settlements set state = :state where id = :id and state <> :state")
                .param("state", state)
                .param("id", settlementId)
                .update();
    }

    private boolean booked(String settlementId, String by) {
        return jdbc.sql("select " + by + " is not null from billing.settlements where id = :id")
                .param("id", settlementId)
                .query(Boolean.class)
                .single();
    }

    /** What one currency's items came to before the provider converted them, in and out, and after. */
    private static final class Converted {
        long ownIn;
        long ownOut;
        long in;
        long out;
    }

    /** What a processed settlement moved, out of clearing, each payment in the currency it was made in. Once. */
    private void book(SettlementSource source, SettlementSource.Settled settlement) {
        var currency = settlement.amount().currency();
        long bank = settlement.amount().minorUnits() + settlement.transfers();
        // Only India's GST is claimed back; what another country taxes a fee with is part of what it cost. CA(confirm)
        boolean claimed = source.by() == Markets.PaymentBy.RAZORPAY;
        long fees = settlement.fees() + (claimed ? 0 : settlement.tax());
        long tax = claimed ? settlement.tax() : 0;
        var converted = new TreeMap<String, Converted>();
        for (var item : settlement.items()) {
            if (item.own() != null && !item.what().ofAHost()) {
                var sum = converted.computeIfAbsent(item.own().currencyCode(), code -> new Converted());
                if (item.credit() > 0) {
                    sum.ownIn += item.own().minorUnits();
                    sum.in += item.credit();
                } else if (item.debit() > 0) {
                    sum.ownOut += item.own().minorUnits();
                    sum.out += item.debit();
                }
            }
        }
        var entries = new ArrayList<LedgerEntry>();
        move(entries, Account.BANK, bank, currency);
        move(entries, Account.GATEWAY_FEES, fees, currency);
        move(entries, Account.GST_INPUT_CREDIT, tax, currency);
        var conversions = new ArrayList<LedgerTransaction.Conversion>();
        long through = 0;
        for (var each : converted.entrySet()) {
            var own = Currency.getInstance(each.getKey());
            var sum = each.getValue();
            through += sum.in - sum.out;
            move(entries, Account.GATEWAY_CLEARING, sum.ownOut - sum.ownIn, own);
            move(entries, Account.FX_CLEARING, sum.ownIn - sum.ownOut, own);
            if (sum.in > 0) {
                conversions.add(LedgerTransaction.Conversion.bySettlement(
                        settlement.id(), Money.of(sum.in, currency), Money.of(sum.ownIn, own)));
            }
            if (sum.out > 0) {
                conversions.add(LedgerTransaction.Conversion.bySettlement(
                        settlement.id(), Money.of(sum.ownOut, own), Money.of(sum.out, currency)));
            }
        }
        move(entries, Account.FX_CLEARING, -through, currency);
        move(entries, Account.GATEWAY_CLEARING, through - bank - fees - tax, currency);
        if (entries.isEmpty()) {
            return;
        }
        var txnId = txn(SETTLEMENT_REF, settlement.id());
        ledger.post(new LedgerTransaction(txnId, SETTLEMENT_REF, ref(settlement.id()), entries, conversions));
        jdbc.sql("update billing.settlements set txn_id = :txn where id = :id and txn_id is null")
                .param("txn", txnId)
                .param("id", settlement.id())
                .update();
    }

    /** The bank sent it back: out of the bank, into what the provider holds for us, until it settles it again. */
    private void takeBack(SettlementSource.Settled settlement) {
        var entries = new ArrayList<LedgerEntry>();
        long amount = settlement.amount().minorUnits();
        move(entries, Account.BANK, -amount, settlement.amount().currency());
        move(entries, Account.GATEWAY_CLEARING, amount, settlement.amount().currency());
        if (entries.isEmpty()) {
            return;
        }
        var txnId = txn(RETURNED_REF, settlement.id());
        ledger.post(new LedgerTransaction(txnId, RETURNED_REF, ref(settlement.id()), entries));
        jdbc.sql("update billing.settlements set returned_txn_id = :txn where id = :id and returned_txn_id is null")
                .param("txn", txnId)
                .param("id", settlement.id())
                .update();
    }

    /** A debit of {@code amount}, a credit when it's below zero, and nothing for nothing. */
    private static void move(List<LedgerEntry> entries, Account account, long amount, Currency currency) {
        if (amount > 0) {
            entries.add(LedgerEntry.debit(account, null, Money.of(amount, currency)));
        } else if (amount < 0) {
            entries.add(LedgerEntry.credit(account, null, Money.of(-amount, currency)));
        }
    }

    private static UUID txn(String ref, String settlementId) {
        return UUID.nameUUIDFromBytes((ref + ":" + settlementId).getBytes(StandardCharsets.UTF_8));
    }

    private static UUID ref(String settlementId) {
        return UUID.nameUUIDFromBytes(settlementId.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Payments we credited, and hosts we paid from the same balance, more than missing-after ago, in the month before, that no
     * settlement has carried.
     */
    private void missingTheirs(SettlementSource source) {
        var before = clock.instant().minus(missingAfter);
        var since = Timestamp.from(before.minus(Duration.ofDays(31)));
        record Missing(String type, String entity, UUID id, Money amount) {}
        var missing = new ArrayList<Missing>(jdbc.sql("""
                        select t.id, t.payment_id, t.amount_paise + t.tax_minor as amount, t.currency from billing.topups t
                        where t.provider = :provider and t.status = 'paid' and t.payment_id is not null
                          and t.paid_at < :before and t.paid_at >= :since
                          and not exists (select 1 from billing.settlement_items i
                                          where i.type = 'payment' and i.entity_id = t.payment_id)
                        """)
                .param("provider", source.by().code())
                .param("before", Timestamp.from(before))
                .param("since", since)
                .query((rs, n) -> new Missing(
                        "payment",
                        rs.getString("payment_id"),
                        rs.getObject("id", UUID.class),
                        Money.of(rs.getLong("amount"), rs.getString("currency"))))
                .list());
        if (source.by() == Markets.PaymentBy.STRIPE) {
            // Hosts outside India are paid from what Stripe holds for us; India's are from RazorpayX, which isn't
            // settled here.
            missing.addAll(jdbc.sql("""
                            select e.ref_id, e.amount_paise, e.currency from billing.ledger_entries e
                            where e.account = 'payouts_paid' and e.ref_type = :paid and e.currency <> 'INR'
                              and e.created_at < :before and e.created_at >= :since
                              and not exists (select 1 from billing.settlement_items i where i.our_id = e.ref_id)
                            """)
                    .param("paid", HostPayoutService.PAID_REF)
                    .param("before", Timestamp.from(before))
                    .param("since", since)
                    .query((rs, n) -> new Missing(
                            "transfer",
                            rs.getString("ref_id"),
                            rs.getObject("ref_id", UUID.class),
                            Money.of(rs.getLong("amount_paise"), rs.getString("currency"))))
                    .list());
        }
        for (var one : missing) {
            insert(
                    source,
                    null,
                    one.entity(),
                    one.type(),
                    one.amount().currencyCode(),
                    new long[4],
                    null,
                    new Match("missing_theirs", one.amount().minorUnits(), one.id()));
        }
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }

    /** Resolves an open item as a known difference, with why, audited. */
    void known(UUID itemId, String reason, AuditTrail.Actor actor) {
        resolve(itemId, "known_difference", null, reason, actor);
    }

    /** Resolves an open item by the approved adjustment that put it right, which must name it in its reference. */
    void adjusted(UUID itemId, UUID adjustmentId, String reason, AuditTrail.Actor actor) {
        var adjustment = adjustments
                .find(adjustmentId)
                .orElseThrow(() -> new Refused("there's no posted adjustment " + adjustmentId));
        if (!adjustment.reference().contains(itemId.toString())) {
            throw new Refused("adjustment " + adjustmentId + " doesn't name this item in its reference");
        }
        resolve(itemId, "adjustment", adjustmentId, reason, actor);
    }

    private void resolve(
            UUID itemId, String resolution, @Nullable UUID adjustmentId, String reason, AuditTrail.Actor actor) {
        transactions.executeWithoutResult(status -> {
            var item = jdbc.sql("select state, settlement_id from billing.settlement_items where id = :id for update")
                    .param("id", itemId)
                    .query((rs, n) -> new String[] {rs.getString("state"), rs.getString("settlement_id")})
                    .optional()
                    .orElseThrow(() -> new Refused("there's no settlement item " + itemId));
            if (!"open".equals(item[0])) {
                throw new Refused("the item isn't open");
            }
            jdbc.sql("""
                            update billing.settlement_items
                            set state = 'resolved', resolution = :resolution, adjustment_id = :adjustment,
                                reason = :reason, resolved_by = :by, resolved_at = :now, version = version + 1
                            where id = :id
                            """)
                    .param("resolution", resolution)
                    .param("adjustment", adjustmentId)
                    .param("reason", reason.strip())
                    .param("by", actor.label())
                    .param("now", Timestamp.from(clock.instant()))
                    .param("id", itemId)
                    .update();
            if (item[1] != null) {
                state(item[1]);
            }
            audit.record(new AuditTrail.Entry(
                    actor,
                    "settlement_item.resolve",
                    "settlement_item",
                    itemId.toString(),
                    reason.strip(),
                    null,
                    adjustmentId == null
                            ? Map.of("resolution", resolution)
                            : Map.of("resolution", resolution, "adjustmentId", adjustmentId.toString())));
        });
        count();
    }

    /** Keeps the open and stale counts right on every instance. */
    @Scheduled(fixedDelayString = "${billing.settlements.count-every}")
    void count() {
        var counts = jdbc.sql("""
                        select count(*) as open, count(*) filter (where found_at < :stale) as stale
                        from billing.settlement_items where state = 'open'
                        """)
                .param("stale", Timestamp.from(clock.instant().minus(staleAfter)))
                .query((rs, n) -> new long[] {rs.getLong("open"), rs.getLong("stale")})
                .single();
        open.set(counts[0]);
        stale.set(counts[1]);
    }

    /** Whether the items of settlements made in a month, and those missing on theirs found in it, are all resolved. */
    long openIn(Instant from, Instant to) {
        return jdbc.sql("""
                        select count(*) from billing.settlement_items i
                        left join billing.settlements s on s.id = i.settlement_id
                        where i.state = 'open'
                          and ((s.settled_at >= :from and s.settled_at < :to)
                               or (i.settlement_id is null and i.found_at >= :from and i.found_at < :to))
                        """)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .query(Long.class)
                .single();
    }
}
