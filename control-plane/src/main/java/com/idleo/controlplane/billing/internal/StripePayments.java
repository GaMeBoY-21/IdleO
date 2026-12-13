package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.billing.StripeApi;
import com.idleo.controlplane.billing.StripeProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Payments through Stripe (ADR 0066), in test mode only for now. A top-up is a Checkout Session
 * (https://docs.stripe.com/api/checkout/sessions): the person pays on Stripe's own page, where Stripe also asks for their
 * address and a business's tax ID, and Stripe Tax adds the tax to the credit. An order is the session, and a payment its
 * PaymentIntent; no card detail passes through us.
 */
@Component
class StripePayments implements PaymentProvider {

    private static final Set<String> FAILED = Set.of("canceled", "requires_payment_method");

    private final StripeApi stripe;
    private final StripeProperties settings;
    private final String webAppUrl;

    StripePayments(StripeApi stripe, StripeProperties settings, @Value("${billing.web-app-url}") String webAppUrl) {
        this.stripe = stripe;
        this.settings = settings;
        this.webAppUrl = webAppUrl.replaceAll("/+$", "");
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
    public boolean takes(Money money) {
        return StripeApi.takes(money);
    }

    @Override
    public Order order(UUID topUpId, Money credit, String receipt, boolean addTax) {
        var back = webAppUrl + "/credit/?topup=" + topUpId;
        var form = new LinkedHashMap<String, String>();
        form.put("mode", "payment");
        form.put("client_reference_id", topUpId.toString());
        form.put("success_url", back);
        form.put("cancel_url", back);
        form.put("line_items[0][quantity]", "1");
        form.put("line_items[0][price_data][currency]", credit.currencyCode().toLowerCase(Locale.ROOT));
        form.put("line_items[0][price_data][unit_amount]", String.valueOf(StripeApi.amount(credit)));
        form.put("line_items[0][price_data][product_data][name]", "IdleO credit");
        if (addTax) {
            form.put("automatic_tax[enabled]", "true");
            form.put("tax_id_collection[enabled]", "true");
            form.put("line_items[0][price_data][tax_behavior]", "exclusive");
            if (settings.taxCode() != null && !settings.taxCode().isBlank()) {
                form.put("line_items[0][price_data][product_data][tax_code]", settings.taxCode());
            }
        }
        form.put("billing_address_collection", "required");
        // The wallet's currency is what's charged: never Stripe's own conversion into another.
        form.put("adaptive_pricing[enabled]", "false");
        form.put("metadata[topup_id]", topUpId.toString());
        form.put("payment_intent_data[metadata][topup_id]", topUpId.toString());
        var session = asked(() -> stripe.post("/v1/checkout/sessions", form, receipt));
        var subtotal =
                StripeApi.money(session.path("amount_subtotal").asLong(), StripeApi.required(session, "currency"));
        return new Order(
                StripeApi.required(session, "id"),
                subtotal.minorUnits(),
                subtotal.currencyCode(),
                StripeApi.required(session, "url"));
    }

    @Override
    public Payment fetchPayment(String paymentId) {
        var sessions = asked(() -> stripe.get(
                "/v1/checkout/sessions",
                Map.of("payment_intent", paymentId, "expand[]", "data.payment_intent.latest_charge")));
        var payment = sessions.path("data").isEmpty()
                ? null
                : payment(sessions.path("data").path(0));
        if (payment == null) {
            throw new Refused(404, "resource_missing", "No top-up's payment has this id");
        }
        return payment;
    }

    @Override
    public @Nullable Payment paymentOf(String orderId) {
        return payment(asked(() -> stripe.get(
                "/v1/checkout/sessions/" + StripeApi.encode(orderId),
                Map.of("expand[]", "payment_intent.latest_charge"))));
    }

    /** By when their sessions were made: one paid the day after is found by its id. */
    @Override
    public List<Payment> payments(Instant from, Instant to) {
        var payments = new ArrayList<Payment>();
        var query = created(from, to);
        query.put("expand[]", "data.payment_intent.latest_charge");
        for (var session : asked(() -> stripe.all("/v1/checkout/sessions", query))) {
            var payment = payment(session);
            if (payment != null) {
                payments.add(payment);
            }
        }
        return payments;
    }

    @Override
    public List<Refund> refunds(Instant from, Instant to) {
        return asked(() -> stripe.all("/v1/refunds", created(from, to))).stream()
                .map(StripePayments::refund)
                .toList();
    }

    /**
     * Our receipt is the idempotency key, which Stripe may forget after a day: a part sent again later than that is first
     * looked for among the payment's refunds, so it's never refunded twice.
     */
    @Override
    public Refund refund(String paymentId, Money amount, String receipt, UUID refundId) {
        for (var earlier : refundsOf(paymentId)) {
            if (receipt.equals(earlier.receipt())) {
                return earlier;
            }
        }
        var form = new LinkedHashMap<String, String>();
        form.put("payment_intent", paymentId);
        form.put("amount", String.valueOf(StripeApi.amount(amount)));
        form.put("reason", "requested_by_customer");
        form.put("metadata[receipt]", receipt);
        form.put("metadata[refund_id]", refundId.toString());
        return refund(asked(() -> stripe.post("/v1/refunds", form, receipt)));
    }

    @Override
    public List<Refund> refundsOf(String paymentId) {
        return asked(() -> stripe.all("/v1/refunds", Map.of("payment_intent", paymentId))).stream()
                .map(StripePayments::refund)
                .toList();
    }

    private static Map<String, String> created(Instant from, Instant to) {
        var query = new LinkedHashMap<String, String>();
        query.put("created[gte]", String.valueOf(from.getEpochSecond()));
        query.put("created[lt]", String.valueOf(to.getEpochSecond()));
        return query;
    }

    /** A session's payment, with its PaymentIntent expanded; null while nobody has tried to pay. */
    static @Nullable Payment payment(JsonNode session) {
        var intent = session.path("payment_intent");
        if (!intent.isObject()) {
            return null;
        }
        var currency = StripeApi.required(session, "currency");
        var charge = intent.path("latest_charge");
        var method = charge.path("payment_method_details");
        var card = method.path("card");
        var error = intent.path("last_payment_error");
        boolean paid = "paid".equals(session.path("payment_status").asString(""));
        return new Payment(
                StripeApi.required(intent, "id"),
                StripeApi.money(session.path("amount_total").asLong(), currency).minorUnits(),
                StripeApi.money(session.path("total_details").path("amount_tax").asLong(0), currency)
                        .minorUnits(),
                currency.toUpperCase(Locale.ROOT),
                status(paid, StripeApi.required(intent, "status"), error.isObject()),
                StripeApi.required(session, "id"),
                StripeApi.optional(method, "type"),
                paid,
                StripeApi.money(charge.path("amount_refunded").asLong(0), currency)
                        .minorUnits(),
                StripeApi.optional(card, "brand"),
                StripeApi.optional(card, "last4"),
                null,
                StripeApi.optional(error, "message"),
                buyer(session.path("customer_details")),
                Instant.ofEpochSecond(
                        charge.isObject()
                                ? charge.path("created").asLong()
                                : intent.path("created").asLong()));
    }

    private static String status(boolean paid, String intent, boolean tried) {
        if (paid) {
            return "captured";
        }
        if (intent.equals("requires_capture")) {
            return "authorized";
        }
        return FAILED.contains(intent) && (tried || intent.equals("canceled")) ? "failed" : "created";
    }

    /** Who paid, as they told Stripe: what an invoice must name. */
    private static @Nullable Buyer buyer(JsonNode details) {
        if (!details.isObject()) {
            return null;
        }
        var address = details.path("address");
        var lines = new ArrayList<String>();
        for (var field : List.of("line1", "line2", "city", "state", "postal_code")) {
            var line = StripeApi.optional(address, field);
            if (line != null) {
                lines.add(line);
            }
        }
        var taxId = details.path("tax_ids").path(0);
        return new Buyer(
                StripeApi.optional(details, "name"),
                List.copyOf(lines),
                StripeApi.optional(address, "country"),
                StripeApi.optional(taxId, "type"),
                StripeApi.optional(taxId, "value"));
    }

    static Refund refund(JsonNode refund) {
        var money = StripeApi.money(refund.path("amount").asLong(), StripeApi.required(refund, "currency"));
        var paymentId = StripeApi.idOf(refund, "payment_intent");
        return new Refund(
                StripeApi.required(refund, "id"),
                paymentId == null ? "" : paymentId,
                money.minorUnits(),
                money.currencyCode(),
                switch (refund.path("status").asString("")) {
                    case "succeeded" -> "processed";
                    case "failed", "canceled" -> "failed";
                    default -> "pending";
                },
                StripeApi.optional(refund.path("metadata"), "receipt"));
    }

    /**
     * A dispute (https://docs.stripe.com/api/disputes/object). What it has taken is what its balance transactions say:
     * withdrawn, less what was put back. An inquiry takes nothing, and closes without a loss.
     */
    static Dispute dispute(JsonNode dispute) {
        var currency = StripeApi.required(dispute, "currency");
        var amount = StripeApi.money(dispute.path("amount").asLong(), currency);
        long taken = 0;
        for (var transaction : dispute.path("balance_transactions")) {
            // In our settlement currency when that isn't the payment's: then only whether anything was taken is known.
            taken -= transaction.path("amount").asLong(0);
        }
        var status = StripeApi.required(dispute, "status");
        var due = dispute.path("evidence_details").path("due_by");
        var paymentId = StripeApi.idOf(dispute, "payment_intent");
        return new Dispute(
                StripeApi.required(dispute, "id"),
                paymentId == null ? StripeApi.required(dispute, "charge") : paymentId,
                amount.minorUnits(),
                amount.currencyCode(),
                taken > 0 ? amount.minorUnits() : 0,
                StripeApi.optional(dispute, "reason"),
                status.startsWith("warning_") ? "inquiry" : "chargeback",
                switch (status) {
                    case "warning_closed", "prevented" -> "closed";
                    default -> status;
                },
                due.isNumber() ? Instant.ofEpochSecond(due.asLong()) : null,
                Instant.ofEpochSecond(dispute.path("created").asLong()));
    }

    /** Stripe's errors as every provider's. */
    private static <T> T asked(Supplier<T> call) {
        try {
            return call.get();
        } catch (StripeApi.Refused e) {
            throw new Refused(e.status(), e.code(), String.valueOf(e.getMessage()));
        } catch (StripeApi.Unreachable e) {
            throw new Unreachable(String.valueOf(e.getMessage()), e);
        }
    }
}
