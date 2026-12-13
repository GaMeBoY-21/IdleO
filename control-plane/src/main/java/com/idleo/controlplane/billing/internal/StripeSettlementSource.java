package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.billing.StripeApi;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Stripe's settlements (ADR 0066): its payouts to our bank, each with every balance transaction it carried
 * (https://docs.stripe.com/payouts/reconciliation), the host transfers made from the same balance among them. What was paid in
 * another currency is in the settlement's, converted by Stripe, and its source says what it was. A payout is read again for
 * {@link #LOOK_BACK}, since one that was paid may still fail. One made by hand can't be itemised, so nothing but its amount is
 * known.
 *
 * <p>Stripe's fee on a payment is expected up to {@code billing.settlements.stripe-fee-basis-points} and a fixed part; any other
 * fee up to {@code billing.settlements.stripe-other-fee-paise}. Both fixed amounts are in rupees, at the reference rate.
 */
@Component
class StripeSettlementSource implements SettlementSource {

    /** A bank may send a payout back within five working days. */
    private static final Duration LOOK_BACK = Duration.ofDays(10);

    private final StripeApi stripe;
    private final ExchangeRates rates;
    private final long feeBasisPoints;
    private final Money fixedFee;
    private final Money otherFee;

    StripeSettlementSource(
            StripeApi stripe,
            ExchangeRates rates,
            @Value("${billing.settlements.stripe-fee-basis-points}") long feeBasisPoints,
            @Value("${billing.settlements.stripe-fee-fixed-paise}") long fixedFee,
            @Value("${billing.settlements.stripe-other-fee-paise}") long otherFee) {
        this.stripe = stripe;
        this.rates = rates;
        this.feeBasisPoints = feeBasisPoints;
        this.fixedFee = Paise.of(fixedFee);
        this.otherFee = Paise.of(otherFee);
    }

    @Override
    public Markets.PaymentBy by() {
        return Markets.PaymentBy.STRIPE;
    }

    @Override
    public String title() {
        return "Stripe";
    }

    @Override
    public boolean enabled() {
        return stripe.enabled();
    }

    @Override
    public List<Settled> settled(LocalDate day) {
        var to = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        try {
            var settled = new ArrayList<Settled>();
            for (var payout : stripe.all(
                    "/v1/payouts",
                    Map.of(
                            "created[gte]", String.valueOf(to.minus(LOOK_BACK).getEpochSecond()),
                            "created[lt]", String.valueOf(to.getEpochSecond())))) {
                settled.add(settled(payout));
            }
            return settled;
        } catch (StripeApi.Refused | StripeApi.Unreachable e) {
            throw new PaymentProvider.Unreachable(String.valueOf(e.getMessage()), e);
        }
    }

    private Settled settled(JsonNode payout) {
        var id = StripeApi.required(payout, "id");
        var amount = StripeApi.money(payout.path("amount").asLong(), StripeApi.required(payout, "currency"));
        var listing = payout.path("reconciliation_status").asString("not_applicable");
        var items = new ArrayList<Carried>();
        long fees = 0;
        long tax = 0;
        if (listing.equals("completed")) {
            for (var transaction :
                    stripe.all("/v1/balance_transactions", Map.of("payout", id, "expand[]", "data.source"))) {
                if (!transaction.path("type").asString("").equals("payout")) {
                    var item = carried(transaction, amount.currencyCode());
                    items.add(item);
                    fees += item.fee();
                    tax += item.tax();
                }
            }
        }
        var trace = payout.path("trace_id");
        return new Settled(
                id,
                amount,
                fees,
                tax,
                // Nothing is booked until Stripe can say what it carried.
                listing.equals("in_progress")
                        ? "pending"
                        : switch (payout.path("status").asString("")) {
                            case "paid" -> "processed";
                            case "failed", "canceled" -> "failed";
                            default -> "pending";
                        },
                StripeApi.optional(trace, "value"),
                Instant.ofEpochSecond(payout.path("arrival_date")
                        .asLong(payout.path("created").asLong())),
                !listing.equals("not_applicable"),
                List.copyOf(items));
    }

    /** One balance transaction (https://docs.stripe.com/reports/balance-transaction-types), by its type and its source. */
    private Carried carried(JsonNode transaction, String currency) {
        var source = transaction.path("source");
        var object = source.path("object").asString("");
        long amount = minor(transaction.path("amount").asLong(), currency);
        long tax = 0;
        for (var part : transaction.path("fee_details")) {
            if (part.path("type").asString("").equals("tax")) {
                tax += minor(part.path("amount").asLong(), currency);
            }
        }
        long fee = minor(transaction.path("fee").asLong(), currency) - tax;
        if (tax < 0) {
            // Given back with its fee.
            fee += tax;
            tax = 0;
        }
        var type = transaction.path("type").asString("");
        var what = switch (type) {
            case "charge", "payment" -> What.PAYMENT;
            case "refund", "payment_refund", "refund_failure" -> amount < 0 ? What.REFUND : What.REFUND_RETURNED;
            case "adjustment" ->
                switch (object) {
                    case "dispute" -> amount < 0 ? What.DISPUTED : What.DISPUTE_RETURNED;
                    case "refund" -> What.REFUND_RETURNED;
                    default -> What.OTHER;
                };
            case "transfer" -> What.TRANSFER;
            case "transfer_refund", "transfer_cancel", "transfer_failure" -> What.TRANSFER_RETURNED;
            case "payout_failure", "payout_cancel" -> What.SETTLEMENT_RETURNED;
            case "stripe_fee", "stripe_fx_fee", "tax_fee" -> What.FEE;
            default -> What.OTHER;
        };
        var transactionId = StripeApi.required(transaction, "id");
        if (what == What.FEE) {
            // A charge of Stripe's own: all of it is the fee.
            return new Carried(
                    what,
                    transactionId,
                    null,
                    0,
                    0,
                    (type.equals("tax_fee") ? 0 : -amount) + fee,
                    (type.equals("tax_fee") ? -amount : 0) + tax,
                    null);
        }
        var key = switch (what) {
            case PAYMENT -> StripeApi.idOf(source, "payment_intent");
            case TRANSFER -> StripeApi.optional(source, "transfer_group");
            case TRANSFER_RETURNED -> group(source);
            default -> object.isEmpty() ? StripeApi.optional(transaction, "source") : StripeApi.optional(source, "id");
        };
        // What comes back has the id of what it undoes: the transaction's own tells them apart.
        boolean first = what == What.PAYMENT || what == What.REFUND || what == What.DISPUTED || what == What.TRANSFER;
        var sourceId = what == What.PAYMENT ? key : StripeApi.idOf(transaction, "source");
        return new Carried(
                what,
                first && sourceId != null ? sourceId : transactionId,
                key,
                Math.max(amount, 0),
                Math.max(-amount, 0),
                fee,
                tax,
                own(source, currency));
    }

    /** Our payout's id, from the transfer a reversal undid. */
    private @Nullable String group(JsonNode source) {
        var group = StripeApi.optional(source, "transfer_group");
        var transfer = StripeApi.idOf(source, "transfer");
        return group != null || transfer == null
                ? group
                : StripeApi.optional(
                        stripe.get("/v1/transfers/" + StripeApi.encode(transfer), Map.of()), "transfer_group");
    }

    private static @Nullable Money own(JsonNode source, String currency) {
        var own = StripeApi.optional(source, "currency");
        if (own == null || own.toUpperCase(Locale.ROOT).equals(currency)) {
            return null;
        }
        var money = StripeApi.money(source.path("amount").asLong(), own);
        return money.isPositive() ? money : null;
    }

    private static long minor(long amount, String currency) {
        return StripeApi.money(amount, currency).minorUnits();
    }

    @Override
    public boolean feeExpected(Carried item, String currency) {
        long kept = item.fee() + item.tax();
        if (kept <= 0) {
            return true;
        }
        var in = Currency.getInstance(currency);
        if (item.what() != What.PAYMENT) {
            return kept <= rates.equivalent(otherFee, in).minorUnits();
        }
        return kept
                <= Math.ceilDiv(item.credit() * feeBasisPoints, 10_000)
                        + rates.equivalent(fixedFee, in).minorUnits();
    }
}
