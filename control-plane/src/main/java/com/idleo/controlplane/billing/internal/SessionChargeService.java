package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.billing.SessionCharges;
import java.math.RoundingMode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Settles and refunds session charges (ADR 0017), always in this order under the renter's wallet lock: the hold
 * shrinks by the charge, the ledger transaction posts, and the hold is topped back up. Shrinking first keeps the
 * wallet's reservation within its balance at every step, which the database insists on.
 *
 * <p>A host in another currency than the renter (ADR 0066) is credited in its own, at the rate the booking locked: the
 * transaction carries the conversion, and our margin is its own line.
 *
 * <p>A charge draws from the renter's credit lots in the spending order (ADR 0039); lost time given back returns to
 * the lots it was drawn from, bought credit first, and to a new free lot for any part whose free lot has expired.
 */
@Service
class SessionChargeService implements SessionCharges {

    static final String CHARGE_REF = "session";
    static final String REFUND_REF = "session_refund";

    private final Ledger ledger;
    private final CreditReservationService reservations;
    private final int commissionPercent;
    private final LegalSettings legal;
    private final Clock clock;
    private final Gst gst;
    private final ExchangeRates rates;

    SessionChargeService(
            Ledger ledger,
            CreditReservationService reservations,
            @Value("${billing.commission-percent}") int commissionPercent,
            LegalSettings legal,
            Clock clock,
            Gst gst,
            ExchangeRates rates) {
        this.rates = rates;
        this.gst = gst;
        this.legal = legal;
        this.clock = clock;
        if (commissionPercent < 0 || commissionPercent > 100) {
            throw new IllegalStateException("billing.commission-percent must be 0 to 100");
        }
        this.ledger = ledger;
        this.reservations = reservations;
        this.commissionPercent = commissionPercent;
    }

    @Override
    public int commissionPercent() {
        return commissionPercent;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Charged settle(Charge charge) {
        var amount = charge.holdTarget().none();
        var hostShare = amount;
        var margin = amount;
        var entries = new ArrayList<LedgerEntry>();
        var hosts = new ArrayList<HostShare>();
        var conversions = new Conversions(amount);
        for (var part : charge.parts()) {
            var shared = share(part);
            amount = amount.plus(shared.amount());
            hostShare = hostShare.plus(shared.share());
            margin = margin.plus(shared.margin());
            hosts.add(shared);
            if (shared.earned().isPositive()) {
                entries.add(LedgerEntry.credit(Account.HOST_PAYABLE, part.hostId(), shared.earned()));
                conversions.paid(shared);
            }
        }
        var commission = amount.minus(hostShare);
        if (amount.isZero()) {
            // An earlier charge was rounded up over these minutes: they're paid for.
            return new Charged(amount, hostShare, commission, List.copyOf(hosts));
        }
        if (commission.isGreaterThan(margin)) {
            entries.add(LedgerEntry.credit(Account.PLATFORM_REVENUE, null, commission.minus(margin)));
        }
        if (margin.isPositive()) {
            entries.add(LedgerEntry.credit(Account.FX_MARGIN, null, margin));
        }
        entries.addAll(conversions.entries());
        // The renter pays the price plus its GST once that's charged (ADR 0039); the host's share and the commission
        // are of the price before it.
        var paid = gst.renterCost(amount);
        ledger.lockWallet(charge.renterId());
        if (reservations.shrinkForSettlement(charge.sessionId(), paid, charge.txnId())) {
            var draws = ledger.draw(charge.renterId(), paid);
            entries.addAll(0, draws);
            entries.addAll(taxOnCharge(charge.renterId(), draws, paid.minus(amount)));
            ledger.post(new LedgerTransaction(
                    charge.txnId(), CHARGE_REF, charge.sessionId(), entries, conversions.conversions()));
            reservations.topUp(charge.sessionId(), charge.holdTarget());
        }
        return new Charged(paid, hostShare, commission, List.copyOf(hosts));
    }

    /** Six-thousandths of a minor unit: a sixtieth of one, a percent at a time. */
    private static final long SHARE_UNITS = 60L * 100;

    /**
     * What a host earns of its part: its minutes' worth less our commission, to the minor unit, in its own currency, and
     * never more than the renter was charged for them. The rest is carried to its next part.
     */
    private HostShare share(Part part) {
        long due = Math.addExact(Math.multiplyExact(part.worthSixtieths(), 100 - commissionPercent), part.carried());
        var earned = Money.of(due / SHARE_UNITS, part.hostCurrency());
        if (part.hostCurrency().equals(part.amount().currency())) {
            earned = earned.min(part.amount());
            return new HostShare(
                    part.hostId(),
                    part.amount(),
                    earned,
                    earned,
                    part.amount().none(),
                    null,
                    due - earned.minorUnits() * SHARE_UNITS);
        }
        var quote = quote(part.quoteId());
        var renterCurrency = part.amount().currency();
        var share = quote.convert(earned, renterCurrency);
        if (share.isGreaterThan(part.amount())) {
            earned = quote.convert(part.amount(), part.hostCurrency(), RoundingMode.DOWN);
            share = quote.convert(earned, renterCurrency).min(part.amount());
        }
        if (share.isZero()) {
            // Worth less than the renter's currency can say: all of it waits for the host's next part.
            earned = earned.none();
        }
        var worth = quote.convert(HourlyPrice.roundUp(part.worthSixtieths(), part.hostCurrency()), renterCurrency);
        var margin = part.amount().minus(worth).orNone().min(part.amount().minus(share));
        return new HostShare(
                part.hostId(),
                part.amount(),
                share,
                earned,
                margin,
                part.quoteId(),
                due - earned.minorUnits() * SHARE_UNITS);
    }

    private ExchangeRates.Quote quote(@Nullable UUID quoteId) {
        return rates.quote(java.util.Objects.requireNonNull(quoteId, "two currencies and no quote between them"))
                .orElseThrow(() -> new IllegalStateException("there's no quote " + quoteId));
    }

    /**
     * What a transaction moves through {@code fx_clearing}: one conversion between the renter's currency and each of the
     * hosts', and one entry a currency.
     */
    private static final class Conversions {
        private final Money none;
        private final LinkedHashMap<UUID, TreeMap<String, Money[]>> byQuote = new LinkedHashMap<>();
        private boolean back;

        Conversions(Money none) {
            this.none = none;
        }

        /** The renter's money becomes a host's. */
        void paid(HostShare share) {
            add(share.quoteId(), share.share(), share.earned());
        }

        /** A host's money becomes the renter's again. */
        void givenBack(RefundPart part) {
            back = true;
            add(part.quoteId(), part.host(), part.earned());
        }

        private void add(@Nullable UUID quoteId, Money renters, Money hosts) {
            if (quoteId == null || !hosts.isPositive()) {
                return;
            }
            byQuote.computeIfAbsent(quoteId, id -> new TreeMap<>())
                    .merge(hosts.currencyCode(), new Money[] {renters, hosts}, (one, other) ->
                            new Money[] {one[0].plus(other[0]), one[1].plus(other[1])});
        }

        List<LedgerTransaction.Conversion> conversions() {
            var all = new ArrayList<LedgerTransaction.Conversion>();
            byQuote.forEach((quoteId, sides) -> sides.values()
                    .forEach(side -> all.add(
                            back
                                    ? new LedgerTransaction.Conversion(quoteId, side[1], side[0])
                                    : new LedgerTransaction.Conversion(quoteId, side[0], side[1]))));
            return all;
        }

        List<LedgerEntry> entries() {
            var renters = none;
            var entries = new ArrayList<LedgerEntry>();
            for (var sides : byQuote.values()) {
                for (var side : sides.values()) {
                    renters = renters.plus(side[0]);
                    entries.add(
                            back
                                    ? LedgerEntry.credit(Account.FX_CLEARING, null, side[1])
                                    : LedgerEntry.debit(Account.FX_CLEARING, null, side[1]));
                }
            }
            if (renters.isPositive()) {
                entries.add(
                        back
                                ? LedgerEntry.debit(Account.FX_CLEARING, null, renters)
                                : LedgerEntry.credit(Account.FX_CLEARING, null, renters));
            }
            return entries;
        }
    }

    /**
     * The GST a charge carries ({@code tax}): what the bought lots it drew from already owe in per_topup goes with
     * their credit ({@code gst_on_unused_credit} credited), and the rest is owed now.
     */
    private List<LedgerEntry> taxOnCharge(UUID renterId, List<LedgerEntry> draws, Money tax) {
        var entries = new ArrayList<LedgerEntry>();
        if (!tax.isPositive()) {
            return entries;
        }
        var carried = tax.none();
        for (var draw : draws) {
            var riding = gst.riding(ledger.lot(java.util.Objects.requireNonNull(draw.lotId())), draw.amount(), true);
            if (riding.isPositive()) {
                entries.add(
                        new LedgerEntry(Account.GST_ON_UNUSED_CREDIT, null, riding, Direction.CREDIT, draw.lotId()));
                carried = carried.plus(riding);
            }
        }
        var rest = tax.minus(carried);
        if (rest.isPositive()) {
            entries.addAll(gst.owed(renterId, rest, true));
        } else if (rest.isNegative()) {
            entries.addAll(gst.owed(renterId, rest.negate(), false));
        }
        return entries;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void refund(UUID sessionId, UUID renterId, UUID txnId, List<RefundPart> parts) {
        if (parts.isEmpty()) {
            return;
        }
        var none = parts.getFirst().host().none();
        var hosts = new LinkedHashMap<UUID, Money>();
        var conversions = new Conversions(none);
        var platform = none;
        var margin = none;
        var total = none;
        for (var part : parts) {
            hosts.merge(part.hostId(), part.earned(), Money::plus);
            conversions.givenBack(part);
            platform = platform.plus(part.platform());
            margin = margin.plus(part.margin());
            total = total.plus(part.host()).plus(part.platform());
        }
        if (!total.isPositive()) {
            return;
        }
        var entries = new ArrayList<LedgerEntry>();
        hosts.forEach((hostId, earned) -> {
            if (earned.isPositive()) {
                entries.add(LedgerEntry.debit(Account.HOST_PAYABLE, hostId, earned));
            }
        });
        if (platform.isGreaterThan(margin)) {
            entries.add(LedgerEntry.debit(Account.PLATFORM_REVENUE, null, platform.minus(margin)));
        }
        if (margin.isPositive()) {
            entries.add(LedgerEntry.debit(Account.FX_MARGIN, null, margin));
        }
        entries.addAll(conversions.entries());
        ledger.lockWallet(renterId);
        // Lost time comes back with the GST it carried (ADR 0039): back to the lots, and no longer owed.
        var back = gst.renterCost(total);
        var returned = giveBack(sessionId, renterId, txnId, back);
        entries.addAll(0, returned);
        var tax = back.minus(total);
        if (tax.isPositive()) {
            var carried = tax.none();
            for (var credit : returned) {
                var lot = ledger.lot(java.util.Objects.requireNonNull(credit.lotId()));
                var riding = gst.riding(lot, credit.amount(), false);
                if (riding.isPositive()) {
                    entries.add(new LedgerEntry(Account.GST_ON_UNUSED_CREDIT, null, riding, Direction.DEBIT, lot.id()));
                    carried = carried.plus(riding);
                }
            }
            var rest = tax.minus(carried);
            if (rest.isPositive()) {
                entries.addAll(gst.owed(renterId, rest, false));
            } else if (rest.isNegative()) {
                entries.addAll(gst.owed(renterId, rest.negate(), true));
            }
        }
        ledger.post(new LedgerTransaction(txnId, REFUND_REF, sessionId, entries, conversions.conversions()));
    }

    /**
     * The credits that give {@code amount} of a session's charge back to the lots it drew from: bought lots first (the
     * last spent), then free ones; a free lot that has expired gets its part back as a new free lot, which expires as a
     * grant does, so given-back time is never lost to an expiry the renter couldn't have avoided.
     */
    private List<LedgerEntry> giveBack(UUID sessionId, UUID renterId, UUID txnId, Money amount) {
        var drawn = ledger.drawnBy(renterId, sessionId, List.of(CHARGE_REF, REFUND_REF));
        var lots = drawn.keySet().stream()
                .map(ledger::lot)
                .sorted(Ledger.SPENDING_ORDER.reversed())
                .toList();
        var now = clock.instant();
        var entries = new ArrayList<LedgerEntry>();
        var expired = amount.none();
        var left = amount;
        for (var lot : lots) {
            if (!left.isPositive()) {
                break;
            }
            var back = drawn.get(lot.id()).isGreaterThan(left) ? left : drawn.get(lot.id());
            left = left.minus(back);
            if (lot.expiresAt() != null && !lot.expiresAt().isAfter(now)) {
                expired = expired.plus(back);
            } else {
                entries.add(LedgerEntry.creditLot(lot.account(), renterId, back, lot.id()));
            }
        }
        // Drawn before lots existed (V49), or more than the lots show: back to a new free lot like the expired part.
        expired = expired.plus(left);
        if (expired.isPositive()) {
            var lot = ledger.openLot(
                    renterId,
                    CreditLot.Kind.FREE,
                    REFUND_REF,
                    txnId,
                    expired,
                    now.plus(legal.credit().freeExpiresAfter()));
            entries.add(LedgerEntry.creditLot(Account.RENTER_WALLET, renterId, expired, lot.id()));
        }
        entries.sort(Comparator.comparing(LedgerEntry::account));
        return entries;
    }
}
