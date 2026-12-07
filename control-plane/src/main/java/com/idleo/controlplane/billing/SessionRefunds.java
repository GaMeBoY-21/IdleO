package com.idleo.controlplane.billing;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.Money;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Giving back part or all of what a session cost, when an admin resolves a renter's report with a refund (ADR 0028).
 * What a session paid is read from its own ledger entries and nothing else, so a refund never exceeds what the renter
 * paid for it, net of everything given back before. A refund comes out of the platform's commission first, and only
 * then out of the hosts' shares, in proportion to what each kept; it's one balanced transaction that credits the
 * renter's wallet and debits the platform's revenue and each host's payable. The trust module calls it.
 */
public interface SessionRefunds {

    /**
     * One host's part: what it kept of the session's charge, or what it gives back of it.
     *
     * @param amount in the renter's currency, at the rate the booking locked when the host's is another (ADR 0066)
     * @param earned the same in the host's own currency, as its payable has it
     */
    record HostPart(UUID hostId, Money amount, Money earned) {

        /** A host that earns in the renter's currency. */
        public HostPart(UUID hostId, Money amount) {
            this(hostId, amount, amount);
        }
    }

    /**
     * What the session's ledger entries come to now.
     *
     * @param renterPaid what the renter paid, less everything given back: settlements, lost time and refunds
     * @param commission what the platform kept of it
     * @param hosts what each host kept, largest first; together with the commission, what the renter paid
     * @param quote the rates the booking locked, when a host earned in another currency
     */
    record Paid(Money renterPaid, Money commission, List<HostPart> hosts, ExchangeRates.@Nullable Quote quote) {

        public Paid(Money renterPaid, Money commission, List<HostPart> hosts) {
            this(renterPaid, commission, hosts, null);
        }

        /** A session that was never charged. */
        public static Paid nothing(Currency currency) {
            return new Paid(Money.zero(currency), Money.zero(currency), List.of());
        }
    }

    /**
     * Where a refund comes from.
     *
     * @param fromCommission the platform's part, taken first
     * @param fromHosts each host's part of the rest; a host that gives nothing back isn't listed
     */
    record Split(Money amount, Money fromCommission, List<HostPart> fromHosts) {

        public Money fromHostsTotal() {
            return fromHosts.stream().map(HostPart::amount).reduce(amount.none(), Money::plus);
        }
    }

    /** A refund that was posted, under its ledger transaction. */
    record Refund(UUID txnId, Split split) {}

    /** What the session's ledger entries come to now; nothing for a session that was never charged. */
    Paid paid(UUID sessionId);

    /**
     * Refunds {@code amount} of the session's charge to its renter, under {@code txnId}, which is derived from what
     * caused it. Runs only inside the caller's database transaction, under the renter's wallet lock; the same {@code
     * txnId} again posts nothing and returns the first refund.
     *
     * @throws IllegalArgumentException when the amount isn't above zero, is more than the renter paid net, or the
     *     session isn't the renter's
     */
    Refund refund(UUID sessionId, UUID renterId, UUID txnId, Money amount);

    /** What reports have given back of the session in all, which its renter's view takes off its charge. */
    java.util.Optional<Money> refunded(UUID sessionId);

    /** The same of each of these sessions; one with no refund isn't in the map. */
    Map<UUID, Money> refunded(Collection<UUID> sessionIds);

    /**
     * Splits a refund of {@code amount}: the commission first, then the hosts' shares in proportion to what each kept,
     * rounded down, with the paise left over going one each to the hosts whose shares lost the most to rounding.
     * Never takes more from anyone than they kept.
     *
     * @throws IllegalArgumentException when the amount isn't above zero or is more than the renter paid
     */
    static Split split(Paid paid, Money amount) {
        if (!amount.isPositive() || amount.isGreaterThan(paid.renterPaid())) {
            throw new IllegalArgumentException("a refund is more than zero and at most what the renter paid");
        }
        var commission = paid.commission().isPositive() ? paid.commission() : amount.none();
        var fromCommission = amount.isGreaterThan(commission) ? commission : amount;
        var rest = amount.minus(fromCommission);
        var hosts =
                paid.hosts().stream().filter(host -> host.amount().isPositive()).toList();
        long kept = hosts.stream().mapToLong(host -> host.amount().minorUnits()).sum();
        if (rest.minorUnits() > kept) {
            throw new IllegalArgumentException("the hosts kept less than the refund needs from them");
        }
        record Share(UUID hostId, long floor, long remainder) {}
        var shares = new ArrayList<Share>();
        long left = rest.minorUnits();
        for (var host : hosts) {
            long exact = Math.multiplyExact(rest.minorUnits(), host.amount().minorUnits());
            shares.add(new Share(host.hostId(), exact / kept, exact % kept));
            left -= exact / kept;
        }
        shares.sort(Comparator.comparingLong(Share::remainder).reversed().thenComparing(Share::hostId));
        var fromHosts = new ArrayList<HostPart>();
        for (var share : shares) {
            long part = share.floor() + (left > 0 ? 1 : 0);
            if (left > 0) {
                left--;
            }
            if (part > 0) {
                fromHosts.add(inItsCurrency(
                        paid,
                        hosts.stream()
                                .filter(host -> host.hostId().equals(share.hostId()))
                                .findFirst()
                                .orElseThrow(),
                        amount.withMinorUnits(part)));
            }
        }
        fromHosts.removeIf(host -> !host.earned().isPositive());
        fromHosts.sort(Comparator.comparing(HostPart::hostId));
        // What a host's currency can't give back exactly, less than a minor unit of it each, is ours to give.
        var fromHostsTotal = fromHosts.stream().map(HostPart::amount).reduce(amount.none(), Money::plus);
        return new Split(amount, amount.minus(fromHostsTotal), List.copyOf(fromHosts));
    }

    /** What a host gives back of {@code part}: in its own currency, rounded down, and that in the renter's. */
    private static HostPart inItsCurrency(Paid paid, HostPart kept, Money part) {
        if (kept.earned().currency().equals(part.currency())) {
            return new HostPart(kept.hostId(), part);
        }
        if (part.equals(kept.amount())) {
            return kept;
        }
        var quote = Objects.requireNonNull(paid.quote(), "two currencies and no quote between them");
        var earned =
                quote.convert(part, kept.earned().currency(), RoundingMode.DOWN).min(kept.earned());
        var back = quote.convert(earned, part.currency()).min(part);
        return new HostPart(kept.hostId(), back, back.isZero() ? earned.none() : earned);
    }
}
