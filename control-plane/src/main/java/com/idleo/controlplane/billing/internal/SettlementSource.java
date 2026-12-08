package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Whoever settles what it took for us to our bank (ADR 0055, ADR 0066): Razorpay and Stripe, each telling its settlements in
 * these words. {@link BankSettlements} matches and books them all.
 */
interface SettlementSource {

    Markets.PaymentBy by();

    String title();

    boolean enabled();

    /**
     * The settlements of a day, and any earlier one that may have changed since. An amount is in the settlement's currency's
     * minor units.
     */
    List<Settled> settled(LocalDate day);

    /** Whether a fee the provider kept is one we expect. */
    boolean feeExpected(Carried item, String currency);

    /** What an item is, which decides what of ours it's compared with. */
    enum What {
        PAYMENT("payment"),
        REFUND("refund"),
        /** A refund the bank sent back. */
        REFUND_RETURNED("adjustment"),
        /** What a lost chargeback took, named by its payment. */
        LOST("adjustment"),
        /** What a dispute took as it opened, named by the dispute. */
        DISPUTED("adjustment"),
        /** What a dispute we won gave back. */
        DISPUTE_RETURNED("adjustment"),
        TRANSFER("transfer"),
        TRANSFER_RETURNED("transfer"),
        /** A settlement our bank sent back, settled again. */
        SETTLEMENT_RETURNED("adjustment"),
        FEE("fee"),
        OTHER("adjustment");

        final String type;

        What(String type) {
            this.type = type;
        }

        boolean ofAHost() {
            return this == TRANSFER || this == TRANSFER_RETURNED;
        }
    }

    /**
     * One thing a settlement carried.
     *
     * @param id the provider's id for it, once a settlement for its kind
     * @param key what ours is found by: a payment, refund, dispute or settlement id of the provider's, or our payout's
     * @param credit what it added to the settlement, before {@code fee}
     * @param debit what it took
     * @param tax the tax on the fee
     * @param own what it was in its own currency, when the provider converted it; null when it didn't
     */
    record Carried(
            What what,
            String id,
            @Nullable String key,
            long credit,
            long debit,
            long fee,
            long tax,
            @Nullable Money own) {}

    /**
     * A settlement.
     *
     * @param fees everything the provider kept, its own charges too
     * @param status {@code processed} once it's in the bank, {@code failed} once the bank sent it back; anything else is on
     *     its way
     * @param itemised false when the provider can't say what it carried
     */
    record Settled(
            String id,
            Money amount,
            long fees,
            long tax,
            String status,
            @Nullable String reference,
            Instant settledAt,
            boolean itemised,
            List<Carried> items) {

        /** What went to hosts from the same balance, less what came back. */
        long transfers() {
            return items.stream()
                    .filter(item -> item.what().ofAHost())
                    .mapToLong(item -> item.debit() - item.credit())
                    .sum();
        }
    }
}
