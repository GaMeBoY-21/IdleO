package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.LogText;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads Razorpay's webhook events (ADR 0039; https://razorpay.com/docs/webhooks/payloads/) for {@link PaymentEvents}:
 * {@code payment.captured} and {@code order.paid} credit a top-up, {@code payment.failed} says why one didn't go through,
 * {@code refund.*} settles a refund and {@code payment.dispute.*} a chargeback.
 */
@Service
class RazorpayEvents {

    private static final Logger log = LoggerFactory.getLogger(RazorpayEvents.class);

    private final RazorpayClient razorpay;
    private final PaymentEvents events;
    private final JsonMapper json = JsonMapper.builder().build();

    RazorpayEvents(RazorpayClient razorpay, PaymentEvents events) {
        this.razorpay = razorpay;
        this.events = events;
    }

    /** Handles one signed event; {@code eventId} is {@code x-razorpay-event-id}. */
    void handle(@Nullable String eventId, byte[] body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (RuntimeException e) {
            throw new PaymentEvents.Unreadable("not JSON");
        }
        var type = root.path("event").asString("");
        if (!"event".equals(root.path("entity").asString("")) || type.isEmpty()) {
            throw new PaymentEvents.Unreadable("not an event");
        }
        var payload = root.path("payload");
        var event = new PaymentEvents.Event(
                eventId == null || eventId.isBlank() ? "body:" + sha256(body) : eventId.strip(),
                type,
                id(payload.path("payment").path("entity")),
                orderOf(payload),
                id(payload.path("refund").path("entity")),
                id(payload.path("dispute").path("entity")));
        events.once(event, () -> handle(event, payload));
    }

    private void handle(PaymentEvents.Event event, JsonNode payload) {
        switch (event.type()) {
            case "payment.captured", "order.paid" ->
                events.captured(razorpay, razorpay.payment(entity(payload, "payment")));
            case "payment.failed" -> events.failed(razorpay.payment(entity(payload, "payment")));
            case "refund.processed", "refund.failed" -> events.refunded(razorpay.refund(entity(payload, "refund")));
            case "payment.dispute.created",
                    "payment.dispute.under_review",
                    "payment.dispute.action_required",
                    "payment.dispute.won",
                    "payment.dispute.lost",
                    "payment.dispute.closed" -> events.disputed(dispute(entity(payload, "dispute")));
            default ->
                log.info(
                        "Razorpay event {} ({}) needs nothing from us",
                        LogText.of(event.id()),
                        LogText.of(event.type()));
        }
    }

    private static JsonNode entity(JsonNode payload, String name) {
        var entity = payload.path(name).path("entity");
        if (!entity.isObject()) {
            throw new PaymentEvents.Unreadable("an event without its " + name);
        }
        return entity;
    }

    /** The dispute entity (https://razorpay.com/docs/webhooks/disputes/), with only its documented fields. */
    private static PaymentProvider.Dispute dispute(JsonNode entity) {
        var respondBy = entity.path("respond_by");
        var createdAt = entity.path("created_at");
        return new PaymentProvider.Dispute(
                required(entity, "id"),
                required(entity, "payment_id"),
                entity.path("amount").asLong(),
                required(entity, "currency"),
                entity.path("amount_deducted").asLong(0),
                optional(entity, "reason_code"),
                optional(entity, "phase"),
                required(entity, "status"),
                respondBy.isNumber() ? Instant.ofEpochSecond(respondBy.asLong()) : null,
                createdAt.isNumber() ? Instant.ofEpochSecond(createdAt.asLong()) : Instant.EPOCH);
    }

    private static String required(JsonNode node, String field) {
        var value = optional(node, field);
        if (value == null) {
            throw new PaymentEvents.Unreadable("a dispute without its " + field);
        }
        return value;
    }

    private static @Nullable String optional(JsonNode node, String field) {
        var value = node.path(field);
        return value.isString() && !value.asString().isEmpty() ? value.asString() : null;
    }

    private static @Nullable String orderOf(JsonNode payload) {
        var order = id(payload.path("order").path("entity"));
        return order != null ? order : optional(payload.path("payment").path("entity"), "order_id");
    }

    private static @Nullable String id(JsonNode entity) {
        return optional(entity, "id");
    }

    private static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
