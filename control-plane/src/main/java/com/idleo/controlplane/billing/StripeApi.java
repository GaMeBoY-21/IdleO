package com.idleo.controlplane.billing;

import com.idleo.controlplane.Money;
import com.idleo.controlplane.OutsideService;
import com.idleo.controlplane.OutsideServices;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * How Stripe is called (ADR 0066), for billing's payments and the payouts module's hosts: form-encoded requests under one
 * pinned API version, an idempotency key on every POST (https://docs.stripe.com/api/idempotent_requests), the webhook's
 * signature (https://docs.stripe.com/webhooks#verify-manually), and amounts as Stripe writes them
 * (https://docs.stripe.com/currencies#special-cases). What's asked for, and what it means, is each adapter's.
 */
@Component
@EnableConfigurationProperties(StripeProperties.class)
public class StripeApi {

    /** The version every request is made and every answer is read in; an upgrade is a change here, tested. */
    static final String VERSION = "2026-11-18.endive";

    /** The most a list call returns at once. */
    private static final int PAGE = 100;

    /** Fewer than the database connections: some calls are made while one is held. */
    private static final int AT_ONCE = 5;

    /** How old a webhook's signature may be: Stripe's own libraries' default. */
    private static final Duration TOLERANCE = Duration.ofMinutes(5);

    /** Currencies with no decimals that Stripe still writes with two, always 00. */
    private static final Set<String> WRITTEN_WITH_TWO = Set.of("ISK", "UGX");

    /** Currencies ISO gives decimals that Stripe writes without: never sent, so never misread. */
    private static final Set<String> WRITTEN_WITH_NONE = Set.of("MGA");

    private final StripeProperties properties;
    private final HttpClient http;
    private final OutsideService service;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    StripeApi(StripeProperties properties, OutsideServices outside, Clock clock) {
        this.properties = properties;
        this.service = outside.service("stripe", AT_ONCE);
        this.http = HttpClient.newBuilder().connectTimeout(properties.timeout()).build();
        this.clock = clock;
    }

    /** Stripe answered with an error that sending the same request again won't change. */
    public static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final int status;
        private final @Nullable String code;

        Refused(int status, @Nullable String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public @Nullable String code() {
            return code;
        }
    }

    /** Stripe couldn't be reached, asked us to slow down, or answered with something that isn't its API's. */
    public static final class Unreachable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unreachable(String message, @Nullable Throwable cause) {
            super(message, cause);
        }
    }

    public boolean enabled() {
        return properties.enabled();
    }

    public JsonNode get(String path, Map<String, String> query) {
        return call(
                request(path + (query.isEmpty() ? "" : "?" + form(query))).GET().build());
    }

    /** A POST under {@code idempotencyKey}: sent again with the same form, it's answered as it was the first time. */
    public JsonNode post(String path, Map<String, String> form, String idempotencyKey) {
        return call(request(path)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Idempotency-Key", idempotencyKey)
                .POST(HttpRequest.BodyPublishers.ofString(form(form)))
                .build());
    }

    /** Every object of a list, page by page (https://docs.stripe.com/api/pagination). */
    public List<JsonNode> all(String path, Map<String, String> query) {
        var all = new ArrayList<JsonNode>();
        var asked = new java.util.LinkedHashMap<>(query);
        asked.put("limit", String.valueOf(PAGE));
        while (true) {
            var page = get(path, asked);
            page.path("data").forEach(all::add);
            if (!page.path("has_more").asBoolean(false) || all.isEmpty()) {
                return all;
            }
            asked.put("starting_after", required(all.getLast(), "id"));
        }
    }

    /** Whether Stripe can be sent this amount exactly. */
    public static boolean takes(Money money) {
        return !WRITTEN_WITH_NONE.contains(money.currencyCode())
                && (money.currency().getDefaultFractionDigits() < 3 || money.minorUnits() % 10 == 0);
    }

    /** An amount as Stripe writes it. */
    public static long amount(Money money) {
        if (!takes(money)) {
            throw new IllegalArgumentException("Stripe doesn't take " + money);
        }
        return WRITTEN_WITH_TWO.contains(money.currencyCode())
                ? Math.multiplyExact(money.minorUnits(), 100)
                : money.minorUnits();
    }

    /** An amount Stripe wrote, in our minor units; one that isn't whole in them is refused, never rounded. */
    public static Money money(long amount, String currency) {
        var code = currency.toUpperCase(Locale.ROOT);
        if (WRITTEN_WITH_NONE.contains(code)) {
            throw new IllegalArgumentException("Stripe's " + code + " isn't taken");
        }
        return Money.of(
                WRITTEN_WITH_TWO.contains(code) ? BigDecimal.valueOf(amount, 2).longValueExact() : amount, code);
    }

    /** The payments endpoint's events are signed under their own secret. */
    public boolean paymentsSigned(byte[] body, @Nullable String signature) {
        return signed(body, signature, properties.webhookSecret());
    }

    /** The connected accounts endpoint's, under theirs. */
    public boolean connectSigned(byte[] body, @Nullable String signature) {
        return signed(body, signature, properties.connectWebhookSecret());
    }

    /**
     * {@code Stripe-Signature: t=<time>,v1=<hex>[,v1=<hex>]}: one v1 is the HMAC-SHA256 of {@code <time>.<body>} under the
     * endpoint's secret (two while it's being rolled), and the time is within five minutes, so an old event that was
     * overheard can't be sent again.
     */
    private boolean signed(byte[] body, @Nullable String header, @Nullable String secret) {
        if (header == null || secret == null || secret.isBlank()) {
            return false;
        }
        String time = null;
        var signatures = new ArrayList<String>();
        for (var part : header.split(",")) {
            var pair = part.strip().split("=", 2);
            if (pair.length == 2 && pair[0].equals("t")) {
                time = pair[1];
            } else if (pair.length == 2 && pair[0].equals("v1")) {
                signatures.add(pair[1]);
            }
        }
        if (time == null || !time.matches("[0-9]{1,12}")) {
            return false;
        }
        long age = Math.abs(clock.instant().getEpochSecond() - Long.parseLong(time));
        if (age > TOLERANCE.toSeconds()) {
            return false;
        }
        var expected = sign(body, time, secret).getBytes(StandardCharsets.US_ASCII);
        boolean matches = false;
        for (var signature : signatures) {
            matches |= MessageDigest.isEqual(expected, signature.getBytes(StandardCharsets.UTF_8));
        }
        return matches;
    }

    /** The v1 signature of a body sent at {@code time} (Unix seconds). */
    public static String sign(byte[] body, String time, String secret) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((time + ".").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A field Stripe's documentation says is always there. */
    public static String required(JsonNode node, String field) {
        var value = optional(node, field);
        if (value == null) {
            throw new Unreachable("Stripe's answer has no " + field, null);
        }
        return value;
    }

    public static @Nullable String optional(JsonNode node, String field) {
        var value = node.path(field);
        return value.isString() && !value.asString().isEmpty() ? value.asString() : null;
    }

    /** An id, or the object it was expanded into. */
    public static @Nullable String idOf(JsonNode node, String field) {
        return node.path(field).isObject() ? optional(node.path(field), "id") : optional(node, field);
    }

    public static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String form(Map<String, String> values) {
        return values.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
    }

    private HttpRequest.Builder request(String path) {
        if (!properties.enabled()) {
            throw new IllegalStateException("Stripe isn't configured: STRIPE_SECRET_KEY");
        }
        return HttpRequest.newBuilder(URI.create(properties.apiUrl().toString().replaceAll("/+$", "") + path))
                .timeout(properties.timeout())
                .header("Authorization", "Bearer " + properties.secretKey())
                .header("Stripe-Version", VERSION)
                .header("Accept", "application/json");
    }

    private JsonNode call(HttpRequest request) {
        HttpResponse<String> response;
        try {
            response = service.call(
                    () -> OutsideService.send(
                            http, request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)),
                    answer -> answer.statusCode() >= 500);
        } catch (IOException e) {
            throw new Unreachable("Stripe couldn't be reached: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unreachable("interrupted while calling Stripe", e);
        }
        int status = response.statusCode();
        if (status >= 500 || status == 429) {
            throw new Unreachable("Stripe answered " + status, null);
        }
        JsonNode node;
        try {
            node = json.readTree(response.body());
        } catch (RuntimeException e) {
            throw new Unreachable("Stripe answered " + status + " with something that isn't JSON", e);
        }
        if (status >= 400) {
            var error = node.path("error");
            throw new Refused(
                    status,
                    optional(error, "code"),
                    Objects.requireNonNullElse(optional(error, "message"), "Stripe refused the request"));
        }
        return node;
    }
}
