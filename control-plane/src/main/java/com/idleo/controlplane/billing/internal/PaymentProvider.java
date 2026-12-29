package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Whoever takes a market's payments (ADR 0066): Razorpay in India, Stripe elsewhere. Top-ups, refunds, chargebacks and
 * the nightly reconciliation speak only to this, so another provider is one more implementation and its webhook. An
 * amount is always in the payment's own currency's minor units, and a provider's own states are told as these:
 *
 * <ul>
 *   <li>a payment: {@code created}, {@code authorized}, {@code captured}, {@code refunded} or {@code failed};
 *   <li>a refund: {@code pending}, {@code processed} or {@code failed};
 *   <li>a dispute: final once {@code won}, {@code lost} or {@code closed}.
 * </ul>
 */
interface PaymentProvider {

    Markets.PaymentBy by();

    /** Its name, as a person knows it. */
    String title();

    /** Whether its keys are set on this server. */
    boolean enabled();

    /** Whether those are live keys, which take real money (ADR 0099). */
    default boolean live() {
        return false;
    }

    /** Whether it can take a payment in this money's currency. */
    boolean takes(Money money);

    /**
     * Starts a payment for {@code credit}, under our receipt, which names it once however often it's sent. With {@code
     * addTax}, the provider works out the tax and adds it on top as the person pays.
     */
    Order order(UUID topUpId, Money credit, String receipt, boolean addTax);

    Payment fetchPayment(String paymentId);

    /** The payment made on an order, once there is one: for a provider whose page sends the person back without it. */
    @Nullable
    Payment paymentOf(String orderId);

    /** Every payment created from {@code from} to {@code to}. */
    List<Payment> payments(Instant from, Instant to);

    /** Every refund created from {@code from} to {@code to}. */
    List<Refund> refunds(Instant from, Instant to);

    /** Refunds part of a payment to where it was paid from; the same receipt never refunds twice. */
    Refund refund(String paymentId, Money amount, String receipt, UUID refundId);

    List<Refund> refundsOf(String paymentId);

    /** A started payment; {@code checkoutUrl} is the provider's own page, for one that has the person pay there. */
    record Order(
            String id,
            long amount,
            String currency,
            @Nullable String checkoutUrl) {}

    /**
     * A payment: {@code amount} is all that was paid, {@code tax} the part of it the provider added as tax. Of a card,
     * only its network and last four digits are kept.
     */
    record Payment(
            String id,
            long amount,
            long tax,
            String currency,
            String status,
            @Nullable String orderId,
            @Nullable String method,
            boolean captured,
            long amountRefunded,
            @Nullable String cardNetwork,
            @Nullable String cardLast4,
            @Nullable String vpa,
            @Nullable String errorDescription,
            @Nullable Buyer buyer,
            Instant createdAt) {

        /** What was paid for the credit itself. */
        long credit() {
            return amount - tax;
        }
    }

    /** Who paid, as they told the provider; only their invoice keeps it. */
    record Buyer(
            @Nullable String name,
            List<String> address,
            @Nullable String country,
            @Nullable String taxIdType,
            @Nullable String taxId) {}

    record Refund(
            String id,
            String paymentId,
            long amount,
            String currency,
            String status,
            @Nullable String receipt) {}

    /** A dispute a renter's bank opened on a payment, as the provider tells it. */
    record Dispute(
            String id,
            String paymentId,
            long amount,
            String currency,
            long amountDeducted,
            @Nullable String reasonCode,
            @Nullable String phase,
            String status,
            @Nullable Instant respondBy,
            Instant createdAt) {}

    /** The provider answered with an error. */
    final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        final int status;
        final @Nullable String code;

        Refused(int status, @Nullable String code, String description) {
            super(description);
            this.status = status;
            this.code = code;
        }

        /** The same request is still being worked on: send it again later, as it was. */
        boolean inProgress() {
            return status == 409;
        }
    }

    /** The provider couldn't be reached, or answered with something that isn't its API's. */
    final class Unreachable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unreachable(String message, @Nullable Throwable cause) {
            super(message, cause);
        }
    }
}
