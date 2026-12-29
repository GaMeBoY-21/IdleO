package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Whoever pays a market's hosts (ADR 0066): RazorpayX in India, Stripe Connect elsewhere. Payouts, their retries and the
 * nightly reconciliation speak only to this; how a host says where the money goes is each provider's own ({@link
 * PayoutMethods}, {@link ConnectedAccounts}). A payout's states are told as RazorpayX's are: queued, pending, processing,
 * processed, failed, rejected, cancelled or reversed.
 */
interface PayoutProvider {

    Markets.PayoutBy by();

    String title();

    /** Whether its keys are set on this server. */
    boolean enabled();

    /** Whether its keys are live ones, which pay real money (ADR 0099). */
    default boolean live() {
        return false;
    }

    /** Whether it can pay people in this country, in its currency. */
    boolean pays(Markets.Market market);

    /** Pays {@code net} to where the host's payouts go; the same payout id never pays twice, however often it's sent. */
    Payout createPayout(String payoutId, String destination, Money net);

    Payout fetchPayout(String id);

    /** Every payout created from {@code from} to {@code to}, both included, in whole seconds. */
    List<Payout> payouts(Instant from, Instant to);

    /**
     * A payout, its amount in its currency's minor units. {@code referenceId} is ours, and the three after {@code utr} say
     * why it stands as it does, in the provider's words.
     */
    record Payout(
            String id,
            long amount,
            String currency,
            String status,
            @Nullable String referenceId,
            @Nullable String fundAccountId,
            @Nullable String utr,
            @Nullable String statusReason,
            @Nullable String statusSource,
            @Nullable String statusDescription,
            Instant createdAt) {}

    /** The provider answered with an error. */
    final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        final int status;
        final @Nullable String code;
        final @Nullable String reason;

        Refused(int status, @Nullable String code, @Nullable String reason, String description) {
            super(description);
            this.status = status;
            this.code = code;
            this.reason = reason;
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
