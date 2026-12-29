package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.OutsideService;
import com.idleo.controlplane.OutsideServices;
import com.idleo.controlplane.Paise;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The calls we make to Razorpay's API (ADR 0039), each with only the fields its documentation lists: create an order
 * (https://razorpay.com/docs/api/orders/create/), fetch a payment (…/api/payments/fetch-with-id/), list a period's
 * payments and refunds (…/api/payments/fetch-all-payments/, …/api/refunds/fetch-all/), and refund a payment
 * (…/api/refunds/create-normal/, with an idempotency key: …/api/refunds/normal-refunds-idempotent/). HTTP basic
 * authentication with the key id and secret; amounts in paise. A call Razorpay refuses throws {@link Refused} with its
 * HTTP status, Razorpay's error code and description; one that can't be made throws {@link Unreachable}.
 */
@Component
@EnableConfigurationProperties({RazorpayProperties.class, PayerHashProperties.class})
class RazorpayClient implements PaymentProvider {

    /** The most a list call returns at once (the documentation's maximum). */
    static final int PAGE = 100;

    /** Fewer than the database connections: some calls are made while one is held. */
    private static final int AT_ONCE = 5;

    private final RazorpayProperties properties;
    private final HttpClient http;
    private final OutsideService service;
    private final JsonMapper json = JsonMapper.builder().build();

    RazorpayClient(RazorpayProperties properties, OutsideServices outside) {
        this.service = outside.service("razorpay", AT_ONCE);
        this.properties = properties;
        this.http = HttpClient.newBuilder().connectTimeout(properties.timeout()).build();
    }

    @Override
    public Markets.PaymentBy by() {
        return Markets.PaymentBy.RAZORPAY;
    }

    @Override
    public String title() {
        return "Razorpay";
    }

    @Override
    public boolean live() {
        return properties.live();
    }

    @Override
    public boolean enabled() {
        return properties.enabled();
    }

    /** Razorpay is India's (ADR 0066): never an amount in another currency sent to it as rupees. */
    @Override
    public boolean takes(Money money) {
        return money.currency().equals(Paise.INR);
    }

    /** An order (https://razorpay.com/docs/api/orders/create/), paid in Checkout on our own page. */
    @Override
    public Order order(UUID topUpId, Money credit, String receipt, boolean addTax) {
        if (addTax) {
            throw new IllegalArgumentException("Razorpay works out no tax");
        }
        return createOrder(rupees(credit), receipt, Map.of("topup_id", topUpId.toString()));
    }

    private long rupees(Money money) {
        if (!takes(money)) {
            throw new IllegalArgumentException("Razorpay takes INR only, not " + money.currencyCode());
        }
        return money.minorUnits();
    }

    /** Checkout hands the payment to our page, which confirms it with its signature: there's nothing to look up. */
    @Override
    public @Nullable Payment paymentOf(String orderId) {
        return null;
    }

    private Order createOrder(long amountPaise, String receipt, Map<String, String> notes) {
        var body = new LinkedHashMap<String, Object>();
        body.put("amount", amountPaise);
        body.put("currency", "INR");
        body.put("receipt", receipt);
        body.put("notes", notes);
        var node = call("POST", "/v1/orders", body);
        return new Order(text(node, "id"), node.path("amount").asLong(), text(node, "currency"), null);
    }

    @Override
    public Payment fetchPayment(String paymentId) {
        return payment(call("GET", "/v1/payments/" + encode(paymentId), null));
    }

    /** Every payment created from {@code from} to {@code to}, a page of 100 at a time. */
    @Override
    public List<Payment> payments(Instant from, Instant to) {
        var all = new ArrayList<Payment>();
        for (int skip = 0; ; skip += PAGE) {
            var page = call(
                    "GET",
                    "/v1/payments?from=" + from.getEpochSecond() + "&to=" + to.getEpochSecond() + "&count=" + PAGE
                            + "&skip=" + skip,
                    null);
            var items = page.path("items");
            items.forEach(item -> all.add(payment(item)));
            if (items.size() < PAGE) {
                return all;
            }
        }
    }

    /** A settlement to our bank (https://razorpay.com/docs/api/settlements/): its amount, Razorpay's fees and their tax. */
    record Settlement(
            String id,
            long amountPaise,
            long feesPaise,
            long taxPaise,
            String status,
            @Nullable String utr,
            Instant createdAt) {}

    /**
     * One item a settlement carried, from the combined settlement reconciliation report
     * (https://razorpay.com/docs/api/settlements/fetch-recon/): a payment, refund, adjustment or transfer, what it
     * credited or debited, its fee and the fee's tax.
     */
    record SettlementItem(
            String entityId,
            String type,
            long creditPaise,
            long debitPaise,
            long feePaise,
            long taxPaise,
            @Nullable String settlementId,
            @Nullable String paymentId) {}

    /** Every settlement created from {@code from} to {@code to}, a page of 100 at a time. */
    List<Settlement> settlements(Instant from, Instant to) {
        var all = new ArrayList<Settlement>();
        for (int skip = 0; ; skip += PAGE) {
            var page = call(
                    "GET",
                    "/v1/settlements?from=" + from.getEpochSecond() + "&to=" + to.getEpochSecond() + "&count=" + PAGE
                            + "&skip=" + skip,
                    null);
            var items = page.path("items");
            items.forEach(item -> all.add(new Settlement(
                    text(item, "id"),
                    item.path("amount").asLong(),
                    item.path("fees").asLong(),
                    item.path("tax").asLong(),
                    text(item, "status"),
                    optional(item, "utr"),
                    Instant.ofEpochSecond(item.path("created_at").asLong()))));
            if (items.size() < PAGE) {
                return all;
            }
        }
    }

    /** What the settlements of one day (India's) carried, item by item, a page of 100 at a time. */
    List<SettlementItem> settlementItems(java.time.LocalDate day) {
        var all = new ArrayList<SettlementItem>();
        for (int skip = 0; ; skip += PAGE) {
            var page = call(
                    "GET",
                    "/v1/settlements/recon/combined?year=" + day.getYear() + "&month=" + day.getMonthValue() + "&day="
                            + day.getDayOfMonth() + "&count=" + PAGE + "&skip=" + skip,
                    null);
            var items = page.path("items");
            items.forEach(item -> all.add(new SettlementItem(
                    text(item, "entity_id"),
                    text(item, "type"),
                    item.path("credit").asLong(),
                    item.path("debit").asLong(),
                    item.path("fee").asLong(),
                    item.path("tax").asLong(),
                    optional(item, "settlement_id"),
                    optional(item, "payment_id"))));
            if (items.size() < PAGE) {
                return all;
            }
        }
    }

    /** Every refund created from {@code from} to {@code to}, a page of 100 at a time. */
    @Override
    public List<Refund> refunds(Instant from, Instant to) {
        var all = new ArrayList<Refund>();
        for (int skip = 0; ; skip += PAGE) {
            var page = call(
                    "GET",
                    "/v1/refunds?from=" + from.getEpochSecond() + "&to=" + to.getEpochSecond() + "&count=" + PAGE
                            + "&skip=" + skip,
                    null);
            var items = page.path("items");
            items.forEach(item -> all.add(refund(item)));
            if (items.size() < PAGE) {
                return all;
            }
        }
    }

    /**
     * Refunds {@code amount} of a payment, at the normal speed, always to where it was paid from. {@code receipt}
     * is ours (letters, digits and underscores, at least 10 of them) and goes as the request's idempotency key too, in
     * {@code X-Refund-Idempotency}: the same receipt with the same body, which the caller makes from the same part every
     * time, refunds nothing twice however often it's sent, so a request whose answer was lost can be sent again.
     * Razorpay answers 409 while a request with the key is still being worked on: send it again later, as it was.
     */
    @Override
    public Refund refund(String paymentId, Money amount, String receipt, UUID refundId) {
        var body = new LinkedHashMap<String, Object>();
        body.put("amount", rupees(amount));
        body.put("speed", "normal");
        body.put("receipt", receipt);
        body.put("notes", Map.of("refund_id", refundId.toString()));
        return refund(call(
                "POST",
                "/v1/payments/" + encode(paymentId) + "/refund",
                body,
                Map.of("X-Refund-Idempotency", receipt)));
    }

    /** The refunds of one payment (https://razorpay.com/docs/api/refunds/fetch-multiple-refund-payment/). */
    @Override
    public List<Refund> refundsOf(String paymentId) {
        var all = new ArrayList<Refund>();
        call("GET", "/v1/payments/" + encode(paymentId) + "/refunds?count=" + PAGE, null)
                .path("items")
                .forEach(item -> all.add(refund(item)));
        return all;
    }

    /**
     * A payment (https://razorpay.com/docs/api/payments/fetch-with-id/): {@code card} is there only when Razorpay
     * includes the card entity (a webhook does). GST is inside our price, so Razorpay adds no tax.
     */
    Payment payment(JsonNode node) {
        var card = node.path("card");
        var created = node.path("created_at");
        return new Payment(
                text(node, "id"),
                node.path("amount").asLong(),
                0,
                text(node, "currency"),
                text(node, "status"),
                optional(node, "order_id"),
                optional(node, "method"),
                node.path("captured").asBoolean(false),
                node.path("amount_refunded").asLong(0),
                card.isObject() ? optional(card, "network") : null,
                card.isObject() ? optional(card, "last4") : null,
                optional(node, "vpa"),
                optional(node, "error_description"),
                null,
                created.isNumber() ? Instant.ofEpochSecond(created.asLong()) : Instant.EPOCH);
    }

    Refund refund(JsonNode node) {
        return new Refund(
                text(node, "id"),
                text(node, "payment_id"),
                node.path("amount").asLong(),
                text(node, "currency"),
                text(node, "status"),
                optional(node, "receipt"));
    }

    private JsonNode call(String method, String path, @Nullable Object body) {
        return call(method, path, body, Map.of());
    }

    private JsonNode call(String method, String path, @Nullable Object body, Map<String, String> headers) {
        if (!properties.enabled()) {
            throw new IllegalStateException("Razorpay isn't configured: RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET");
        }
        var credentials = Base64.getEncoder()
                .encodeToString((properties.keyId() + ":" + properties.keySecret()).getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(
                        URI.create(properties.apiUrl().toString().replaceAll("/+$", "") + path))
                .timeout(properties.timeout())
                .header("Authorization", "Basic " + credentials)
                .header("Accept", "application/json");
        headers.forEach(request::header);
        if (body == null) {
            request.GET();
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        }
        HttpResponse<String> response;
        try {
            response = service.call(
                    () -> OutsideService.send(
                            http, request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)),
                    answer -> answer.statusCode() >= 500);
        } catch (IOException e) {
            throw new Unreachable("Razorpay couldn't be reached: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unreachable("interrupted while calling Razorpay", e);
        }
        JsonNode node;
        try {
            node = json.readTree(response.body());
        } catch (RuntimeException e) {
            throw new Unreachable("Razorpay answered " + response.statusCode() + " with something that isn't JSON", e);
        }
        if (response.statusCode() >= 400) {
            var error = node.path("error");
            throw new Refused(
                    response.statusCode(),
                    optional(error, "code"),
                    Objects.requireNonNullElse(optional(error, "description"), "Razorpay refused the request"));
        }
        return node;
    }

    private static String text(JsonNode node, String field) {
        var value = optional(node, field);
        if (value == null) {
            throw new Unreachable("Razorpay's answer has no " + field, null);
        }
        return value;
    }

    private static @Nullable String optional(JsonNode node, String field) {
        var value = node.path(field);
        return value.isMissingNode() || value.isNull() || value.asString().isEmpty() ? null : value.asString();
    }

    private static String encode(String id) {
        return URLEncoder.encode(id, StandardCharsets.UTF_8);
    }
}
