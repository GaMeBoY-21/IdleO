package com.idleo.controlplane.billing;

import com.idleo.controlplane.Money;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Charging a session's minutes (ADR 0017), for metering. Each settlement is one balanced ledger transaction:
 * the renter's wallet is debited, each host's payable credited its share, and the platform's revenue credited
 * the commission. In the same database transaction the session's hold shrinks by the charge and is topped back
 * up. Both methods run only inside the caller's transaction, and a {@code txnId} posted before posts nothing.
 */
public interface SessionCharges {

    /**
     * One host's part of a settlement: what the renter is charged for its minutes, before tax, and what those minutes are
     * worth to the host before commission, in its own currency (ADR 0066).
     *
     * @param amount in the renter's currency, already rounded
     * @param worthSixtieths in sixtieths of a minor unit of {@code hostCurrency}, exact: its minutes times its price an hour
     * @param quoteId the quote the booking locked, when the two currencies differ
     * @param carried what an earlier release left below a minor unit on this session, in six-thousandths of one; the
     *     ledger carries each laptop's fraction itself now (ADR 0098)
     */
    record Part(
            UUID hostId,
            Money amount,
            long worthSixtieths,
            Currency hostCurrency,
            @Nullable UUID quoteId,
            long carried) {

        /** A part whose host earns in the renter's currency, at a whole number of minor units. */
        public Part(UUID hostId, Money amount) {
            this(hostId, amount, Math.multiplyExact(amount.minorUnits(), 60), amount.currency(), null, 0);
        }
    }

    /**
     * @param holdTarget what the hold is topped up to afterwards, at most: 30 minutes at the session's price,
     *     capped by what's left of its spending cap. The renter's available balance limits it further.
     */
    record Charge(UUID sessionId, UUID renterId, UUID txnId, List<Part> parts, Money holdTarget) {}

    /** An amount split into the host's share and the platform's commission, in one currency. */
    record Split(Money amount, Money hostShare, Money commission) {}

    /**
     * One host's part of a settlement as it was posted.
     *
     * @param share the host's share in the renter's currency, at the reference rate
     * @param earned the same in the host's currency, which its payable was credited
     * @param margin our margin on the conversion, out of what's left of {@code amount} after the share
     */
    record HostShare(
            UUID hostId,
            Money amount,
            Money share,
            Money earned,
            Money margin,
            @Nullable UUID quoteId) {

        /** A part whose host earns in the renter's currency. */
        public HostShare(UUID hostId, Money amount, Money share) {
            this(hostId, amount, share, share, amount.none(), null);
        }
    }

    /** What a settlement charged, in all and for each host; {@code commission} has the margin in it. */
    record Charged(Money amount, Money hostShare, Money commission, List<HostShare> hosts) {}

    /**
     * Settles a charge. Minutes worth less than a minor unit may come to nothing this time, once an earlier charge was
     * rounded up over them: nothing is posted, and nothing is charged.
     */
    Charged settle(Charge charge);

    /**
     * One host's part of a refund, in the proportions of the settlement it reverses.
     *
     * @param host the host's part in the renter's currency, and {@code earned} the same in the host's own
     * @param platform ours, {@code margin} of it from the conversion's margin
     * @param settlement the settlement's ledger transaction whose minutes are given back, when known
     */
    record RefundPart(
            UUID hostId,
            Money host,
            Money platform,
            Money earned,
            Money margin,
            @Nullable UUID quoteId,
            @Nullable UUID settlement) {

        public RefundPart(UUID hostId, Money host, Money platform, Money earned, Money margin, @Nullable UUID quoteId) {
            this(hostId, host, platform, earned, margin, quoteId, null);
        }

        /** A part whose host earned in the renter's currency. */
        public RefundPart(UUID hostId, Money host, Money platform) {
            this(hostId, host, platform, host, platform.none(), null);
        }

        /** The same, saying which settlement it gives back. */
        public RefundPart of(UUID settlementTxn) {
            return new RefundPart(hostId, host, platform, earned, margin, quoteId, settlementTxn);
        }
    }

    /**
     * Gives charged minutes back: credits the renter's wallet, and debits each host's payable and the platform's
     * revenue by their parts. The hold doesn't change.
     */
    void refund(UUID sessionId, UUID renterId, UUID txnId, List<RefundPart> parts);

    /** The platform's commission, in percent. */
    int commissionPercent();

    /** Splits {@code amount} into the host's share, rounded down, and the commission, which keeps the rest. */
    static Split split(Money amount, int commissionPercent) {
        var hostShare = amount.withMinorUnits(Math.multiplyExact(amount.minorUnits(), 100 - commissionPercent) / 100);
        return new Split(amount, hostShare, amount.minus(hostShare));
    }
}
