package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.LogText;
import com.idleo.controlplane.billing.StripeApi;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads Stripe's payment events (ADR 0066; https://docs.stripe.com/api/events/types) for {@link PaymentEvents}. A session's
 * event only says which payment to look at: it's fetched, so an old or repeated event never says more than Stripe does now.
 */
@Service
class StripeEvents {

    private static final Logger log = LoggerFactory.getLogger(StripeEvents.class);

    private final StripePayments stripe;
    private final PaymentEvents events;
    private final JsonMapper json = JsonMapper.builder().build();

    StripeEvents(StripePayments stripe, PaymentEvents events) {
        this.stripe = stripe;
        this.events = events;
    }

    /** Handles one signed event. */
    void handle(byte[] body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (RuntimeException e) {
            throw new PaymentEvents.Unreadable("not JSON");
        }
        var id = StripeApi.optional(root, "id");
        var type = StripeApi.optional(root, "type");
        var object = root.path("data").path("object");
        if (!"event".equals(root.path("object").asString("")) || id == null || type == null || !object.isObject()) {
            throw new PaymentEvents.Unreadable("not an event");
        }
        var about = StripeApi.optional(object, "id");
        var event = new PaymentEvents.Event(
                id,
                type,
                StripeApi.idOf(object, "payment_intent"),
                type.startsWith("checkout.session.") ? about : null,
                type.startsWith("refund.") ? about : null,
                type.startsWith("charge.dispute.") ? about : null);
        events.once(event, () -> handle(event, object));
    }

    private void handle(PaymentEvents.Event event, JsonNode object) {
        switch (event.type()) {
            case "checkout.session.completed", "checkout.session.async_payment_succeeded" -> {
                var payment = paymentOf(event);
                if (payment != null && payment.captured()) {
                    events.captured(stripe, payment);
                }
            }
            case "checkout.session.async_payment_failed" -> {
                var payment = paymentOf(event);
                if (payment != null && !payment.captured()) {
                    events.failed(payment);
                }
            }
            case "refund.created", "refund.updated", "refund.failed" -> events.refunded(StripePayments.refund(object));
            case "charge.dispute.created",
                    "charge.dispute.updated",
                    "charge.dispute.funds_withdrawn",
                    "charge.dispute.funds_reinstated",
                    "charge.dispute.closed" -> events.disputed(StripePayments.dispute(object));
            default ->
                log.info(
                        "Stripe event {} ({}) needs nothing from us", LogText.of(event.id()), LogText.of(event.type()));
        }
    }

    private PaymentProvider.@Nullable Payment paymentOf(PaymentEvents.Event event) {
        if (event.orderId() == null) {
            throw new PaymentEvents.Unreadable("a session's event without its session");
        }
        try {
            return stripe.paymentOf(event.orderId());
        } catch (PaymentProvider.Refused e) {
            log.error("Stripe doesn't know session {}, which its own event named", LogText.of(event.orderId()));
            return null;
        }
    }
}
