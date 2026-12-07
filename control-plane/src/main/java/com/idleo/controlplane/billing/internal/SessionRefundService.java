package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.billing.SessionRefunds;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refunds for resolved reports (ADR 0028), from the session's own ledger entries: its settlements ({@code session}),
 * lost-time refunds ({@code session_refund}) and earlier report refunds ({@code dispute_refund}), all of which name
 * the session as their reference. What a report gives back is free credit in a lot of its own that never expires
 * (ADR 0039): the renter was wronged, so they don't lose it, and it can't be paid out as cash. A host's part of earnings
 * already paid out is recovered from the host ({@link Clawbacks}, ADR 0040).
 */
@Service
class SessionRefundService implements SessionRefunds {

    static final String REFUND_REF = "dispute_refund";

    private static final List<String> SESSION_REFS =
            List.of(SessionChargeService.CHARGE_REF, SessionChargeService.REFUND_REF, REFUND_REF);

    private final Ledger ledger;
    private final JdbcClient jdbc;
    private final Clawbacks clawbacks;
    private final ExchangeRates rates;

    SessionRefundService(Ledger ledger, JdbcClient jdbc, Clawbacks clawbacks, ExchangeRates rates) {
        this.rates = rates;
        this.ledger = ledger;
        this.jdbc = jdbc;
        this.clawbacks = clawbacks;
    }

    /** One account's net for the session in one currency: credits less debits. */
    private record Net(Account account, @Nullable UUID ownerId, Money net) {}

    @Override
    public Paid paid(UUID sessionId) {
        return paid(sessionId, nets(sessionId));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Refund refund(UUID sessionId, UUID renterId, UUID txnId, Money amount) {
        var posted = posted(sessionId, txnId);
        if (posted != null) {
            return posted;
        }
        ledger.lockWallet(renterId);
        var nets = nets(sessionId);
        boolean renters = nets.stream()
                .filter(net -> net.account() == Account.RENTER_WALLET)
                .allMatch(net -> renterId.equals(net.ownerId()));
        if (!renters) {
            throw new IllegalArgumentException("session " + sessionId + " wasn't charged to this renter");
        }
        var split = SessionRefunds.split(paid(sessionId, nets), amount);
        var entries = new ArrayList<LedgerEntry>();
        var lot = ledger.openLot(renterId, CreditLot.Kind.FREE, REFUND_REF, txnId, amount, null);
        entries.add(LedgerEntry.creditLot(Account.RENTER_WALLET, renterId, amount, lot.id()));
        // Our part is what we kept: the commission first, then the conversion's margin.
        var margin = nets.stream()
                .filter(net -> net.account() == Account.FX_MARGIN)
                .map(Net::net)
                .reduce(amount.none(), Money::plus);
        var revenue = nets.stream()
                .filter(net -> net.account() == Account.PLATFORM_REVENUE)
                .map(Net::net)
                .reduce(amount.none(), Money::plus);
        var fromMargin = split.fromCommission().minus(revenue.orNone()).orNone().min(margin.orNone());
        if (split.fromCommission().isGreaterThan(fromMargin)) {
            entries.add(LedgerEntry.debit(
                    Account.PLATFORM_REVENUE, null, split.fromCommission().minus(fromMargin)));
        }
        if (fromMargin.isPositive()) {
            entries.add(LedgerEntry.debit(Account.FX_MARGIN, null, fromMargin));
        }
        // A host in another currency gives back its own, converted at the rate the booking locked.
        var converted = new TreeMap<String, Money[]>();
        for (var host : split.fromHosts()) {
            entries.add(LedgerEntry.debit(Account.HOST_PAYABLE, host.hostId(), host.earned()));
            if (!host.earned().currency().equals(amount.currency())) {
                converted.merge(
                        host.earned().currencyCode(), new Money[] {host.earned(), host.amount()}, (one, other) ->
                                new Money[] {one[0].plus(other[0]), one[1].plus(other[1])});
            }
        }
        var conversions = new ArrayList<LedgerTransaction.Conversion>();
        var back = amount.none();
        for (var sides : converted.values()) {
            entries.add(LedgerEntry.credit(Account.FX_CLEARING, null, sides[0]));
            back = back.plus(sides[1]);
            conversions.add(new LedgerTransaction.Conversion(
                    Objects.requireNonNull(quoteOf(sessionId)).id(), sides[0], sides[1]));
        }
        if (back.isPositive()) {
            entries.add(LedgerEntry.debit(Account.FX_CLEARING, null, back));
        }
        ledger.post(new LedgerTransaction(txnId, REFUND_REF, sessionId, entries, conversions));
        // A host's part of earnings already paid out is a clawback (ADR 0040).
        for (var host : split.fromHosts()) {
            clawbacks.afterRefund(txnId, sessionId, host.hostId(), host.earned());
        }
        return new Refund(txnId, split);
    }

    @Override
    public Optional<Money> refunded(UUID sessionId) {
        return Optional.ofNullable(refunded(List.of(sessionId)).get(sessionId));
    }

    @Override
    public Map<UUID, Money> refunded(Collection<UUID> sessionIds) {
        var refunded = new HashMap<UUID, Money>();
        jdbc.sql("""
                        select ref_id, currency, sum(amount_paise) as amount from billing.ledger_entries
                        where ref_id in (:sessionIds) and ref_type = :refType and account = :account
                        group by ref_id, currency
                        """)
                .param("sessionIds", sessionIds)
                .param("refType", REFUND_REF)
                .param("account", Account.RENTER_WALLET.dbValue)
                .query(rs -> {
                    refunded.put(
                            rs.getObject("ref_id", UUID.class),
                            Money.of(rs.getLong("amount"), rs.getString("currency")));
                });
        return refunded;
    }

    private List<Net> nets(UUID sessionId) {
        return jdbc.sql("""
                        select account, owner_id, currency,
                               sum(case direction when 'credit' then amount_paise else -amount_paise end) as net
                        from billing.ledger_entries
                        where ref_id = :sessionId and ref_type in (:refTypes)
                        group by account, owner_id, currency
                        """)
                .param("sessionId", sessionId)
                .param("refTypes", SESSION_REFS)
                .query((rs, n) -> new Net(
                        Account.fromDb(rs.getString("account")),
                        rs.getObject("owner_id", UUID.class),
                        Money.of(rs.getLong("net"), rs.getString("currency"))))
                .list();
    }

    /** The quote the session's booking locked, from its conversions; null when it has none. */
    private ExchangeRates.@Nullable Quote quoteOf(UUID sessionId) {
        return jdbc.sql("""
                        select c.quote_id from billing.ledger_entries e
                        join billing.fx_conversions c on c.txn_id = e.txn_id
                        where e.ref_id = :sessionId and e.ref_type in (:refTypes) limit 1
                        """)
                .param("sessionId", sessionId)
                .param("refTypes", SESSION_REFS)
                .query(UUID.class)
                .optional()
                .flatMap(rates::quote)
                .orElse(null);
    }

    private Paid paid(UUID sessionId, List<Net> nets) {
        var renter = nets.stream()
                .filter(net -> net.account().isRenterCredit())
                .map(Net::net)
                .findFirst()
                .orElse(null);
        if (renter == null) {
            return Paid.nothing(Paise.INR);
        }
        var renterPaid = renter.none();
        var quote = nets.stream().anyMatch(net -> net.account() == Account.FX_CLEARING) ? quoteOf(sessionId) : null;
        var hosts = new ArrayList<HostPart>();
        for (var net : nets) {
            switch (net.account()) {
                case RENTER_WALLET, RENTER_PURCHASED -> renterPaid = renterPaid.minus(net.net());
                case HOST_PAYABLE ->
                    hosts.add(new HostPart(
                            Objects.requireNonNull(net.ownerId()),
                            net.net().currency().equals(renter.currency())
                                    ? net.net()
                                    : Objects.requireNonNull(quote).convert(net.net(), renter.currency()),
                            net.net()));
                // GST on the charge (ADR 0039): a report gives back the price, never the tax, which a credit note
                // corrects if it has to.
                case TAX_CGST, TAX_SGST, TAX_IGST, GST_ON_UNUSED_CREDIT -> renterPaid = renterPaid.minus(net.net());
                case PLATFORM_REVENUE, FX_MARGIN, FX_CLEARING -> {}
                default -> throw new IllegalStateException("a session's entries never touch " + net.account());
            }
        }
        // What the hosts didn't keep is ours: the commission, and the margin and the rounding of a conversion.
        var commission = renterPaid.minus(hosts.stream().map(HostPart::amount).reduce(renter.none(), Money::plus));
        hosts.sort(Comparator.comparing((HostPart host) -> host.amount().minorUnits())
                .reversed()
                .thenComparing(HostPart::hostId));
        return new Paid(renterPaid, commission, List.copyOf(hosts), quote);
    }

    /** The refund already posted under {@code txnId}, read back from its entries; null if there isn't one. */
    private @Nullable Refund posted(UUID sessionId, UUID txnId) {
        var entries = jdbc.sql("""
                        select account, owner_id, amount_paise, currency from billing.ledger_entries
                        where txn_id = :txnId and ref_type = :refType
                        """)
                .param("txnId", txnId)
                .param("refType", REFUND_REF)
                .query((rs, n) -> new Net(
                        Account.fromDb(rs.getString("account")),
                        rs.getObject("owner_id", UUID.class),
                        Money.of(rs.getLong("amount_paise"), rs.getString("currency"))))
                .list();
        if (entries.isEmpty()) {
            return null;
        }
        var amount = entries.stream()
                .filter(entry -> entry.account() == Account.RENTER_WALLET)
                .map(Net::net)
                .findFirst()
                .orElseThrow();
        var fromHosts = new ArrayList<HostPart>();
        for (var entry : entries) {
            if (entry.account() == Account.HOST_PAYABLE) {
                fromHosts.add(new HostPart(
                        Objects.requireNonNull(entry.ownerId()),
                        entry.net().currency().equals(amount.currency())
                                ? entry.net()
                                : Objects.requireNonNull(quoteOf(sessionId)).convert(entry.net(), amount.currency()),
                        entry.net()));
            }
        }
        fromHosts.sort(Comparator.comparing(HostPart::hostId));
        var hosts = fromHosts.stream().map(HostPart::amount).reduce(amount.none(), Money::plus);
        return new Refund(txnId, new Split(amount, amount.minus(hosts), List.copyOf(fromHosts)));
    }
}
