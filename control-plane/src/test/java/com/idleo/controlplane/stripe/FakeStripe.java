package com.idleo.controlplane.stripe;

import com.idleo.controlplane.billing.StripeApi;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A stateful fake of the parts of Stripe's API we call (ADR 0066), for the tests: Checkout Sessions, their payments with
 * the tax Stripe Tax adds, refunds and disputes, with the fields its documentation lists. As Stripe does, it answers a POST
 * sent again under the same Idempotency-Key as it did the first time, until {@link #forgetKeys}. A test pays a session and
 * builds the signed event Stripe would send.
 */
public final class FakeStripe implements AutoCloseable {

    public static final String SECRET_KEY = "sk_test_idleofake";
    public static final String WEBHOOK_SECRET = "whsec_fake_payments";
    public static final String CONNECT_WEBHOOK_SECRET = "whsec_fake_connect";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final Map<String, ObjectNode> sessions = new ConcurrentHashMap<>();
    private final Map<String, ObjectNode> refunds = new ConcurrentHashMap<>();
    private final Map<String, ObjectNode> accounts = new ConcurrentHashMap<>();
    private final Map<String, ObjectNode> transfers = new ConcurrentHashMap<>();
    private final Map<String, ObjectNode> payouts = new ConcurrentHashMap<>();
    private final Map<String, List<ObjectNode>> carried = new ConcurrentHashMap<>();
    private final Map<String, String> answered = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    /** Every form posted, in order, with its path under {@code path}. */
    public final List<Map<String, String>> posted = new CopyOnWriteArrayList<>();

    /** Stripe's clock, for what it stamps and signs; a test shares the control plane's. */
    public volatile Clock clock = Clock.systemUTC();

    public FakeStripe() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /** Stripe may forget an idempotency key after a day. */
    public void forgetKeys() {
        answered.clear();
    }

    /** The person pays the session on Stripe's page, which added {@code tax}; returns the payment's id. */
    public String pay(String sessionId, long tax) {
        var session = sessions.get(sessionId);
        var paymentId = id("pi_test_");
        long total = session.get("amount_subtotal").asLong() + tax;
        session.put("amount_total", total);
        session.putObject("total_details")
                .put("amount_discount", 0)
                .put("amount_shipping", 0)
                .put("amount_tax", tax);
        session.put("status", "complete").put("payment_status", "paid");
        var buyer = session.putObject("customer_details");
        buyer.put("name", "Grace Example").put("email", "grace@example.com");
        buyer.putObject("address")
                .put("line1", "1 Example Street")
                .put("city", "Albany")
                .put("state", "NY")
                .put("postal_code", "12207")
                .put("country", "US");
        buyer.putArray("tax_ids").addObject().put("type", "us_ein").put("value", "12-3456789");
        var intent = session.putObject("payment_intent");
        intent.put("id", paymentId).put("object", "payment_intent").put("status", "succeeded");
        intent.put("created", now());
        var charge = intent.putObject("latest_charge");
        charge.put("id", id("ch_test_")).put("created", now()).put("amount_refunded", 0);
        charge.putObject("payment_method_details")
                .put("type", "card")
                .putObject("card")
                .put("brand", "visa")
                .put("last4", "4242");
        return paymentId;
    }

    /** The host finishes Stripe's pages and Stripe is satisfied: the account can be paid; or it wants more, and can't be. */
    public ObjectNode verify(String accountId, boolean satisfied) {
        var account = accounts.get(accountId);
        account.put("details_submitted", true).put("payouts_enabled", satisfied);
        account.putObject("capabilities").put("transfers", satisfied ? "active" : "inactive");
        var due = account.putObject("requirements").putArray("currently_due");
        if (!satisfied) {
            due.add("individual.verification.document");
        }
        return account;
    }

    /** The transfers made for one of our payouts. */
    public List<ObjectNode> transfersFor(String payoutId) {
        return transfers.values().stream()
                .filter(transfer -> transfer.path("transfer_group").asString("").equals(payoutId))
                .toList();
    }

    /** A dispute on a payment, as its events carry it; {@code taken} once its funds have been withdrawn. */
    public ObjectNode dispute(String disputeId, String paymentId, String status, boolean taken) {
        var session = session(paymentId);
        var dispute = JSON.createObjectNode();
        dispute.put("id", disputeId).put("object", "dispute").put("payment_intent", paymentId);
        dispute.put("charge", "ch_test").put("created", now());
        dispute.put("amount", session.get("amount_total").asLong());
        dispute.put("currency", session.get("currency").asString());
        dispute.put("reason", "fraudulent").put("status", status);
        dispute.putObject("evidence_details").put("due_by", now() + 604_800);
        var moved = dispute.putArray("balance_transactions");
        if (taken) {
            moved.addObject().put("amount", -session.get("amount_total").asLong());
        }
        return dispute;
    }

    public ObjectNode sessionObject(String sessionId) {
        // An event carries ids where the API was asked to expand them.
        var session = sessions.get(sessionId).deepCopy();
        if (session.path("payment_intent").isObject()) {
            session.put(
                    "payment_intent", session.path("payment_intent").path("id").asString());
        }
        return session;
    }

    /** An event's body. */
    public String event(String type, ObjectNode object) {
        var event = JSON.createObjectNode();
        event.put("id", id("evt_test_"))
                .put("object", "event")
                .put("type", type)
                .put("created", now());
        event.putObject("data").set("object", object);
        return event.toString();
    }

    /** The {@code Stripe-Signature} of a body sent {@code secondsAgo}. */
    public String signature(String body, String secret, long secondsAgo) {
        var time = String.valueOf(now() - secondsAgo);
        return "t=" + time + ",v1=" + StripeApi.sign(body.getBytes(StandardCharsets.UTF_8), time, secret) + ",v0=old";
    }

    /**
     * A payout to our bank, on its way, in {@code currency}: what it carries is added by the calls below, which keep its amount
     * what they come to, and {@link #arrive} says how it ended.
     */
    public String settle(String currency) {
        var payout = JSON.createObjectNode();
        payout.put("id", id("po_test_")).put("object", "payout").put("created", now());
        payout.put("arrival_date", now()).put("amount", 0).put("currency", currency);
        payout.put("automatic", true).put("status", "in_transit").put("reconciliation_status", "in_progress");
        payout.putNull("trace_id");
        payouts.put(payout.get("id").asString(), payout);
        carried.put(payout.get("id").asString(), new CopyOnWriteArrayList<>());
        return payout.get("id").asString();
    }

    public void arrive(String payoutId, String status) {
        var payout = payouts.get(payoutId);
        payout.put("status", status).put("reconciliation_status", "completed");
        payout.putObject("trace_id").put("status", "supported").put("value", "TRACE" + payoutId.substring(8));
        var own = transaction(payoutId, "payout", -payout.get("amount").asLong(), 0);
        own.set("source", payout.deepCopy());
        if (carried.get(payoutId).stream()
                .noneMatch(each -> each.get("type").asString().equals("payout"))) {
            carried.get(payoutId).add(own);
        }
    }

    /** Made by hand in Stripe's dashboard: Stripe can't say what it carried. */
    public void byHand(String payoutId, long amount) {
        payouts.get(payoutId)
                .put("automatic", false)
                .put("status", "paid")
                .put("amount", amount)
                .put("reconciliation_status", "not_applicable");
    }

    /** A payment, {@code amount} of it in the payout's currency, less Stripe's fee. */
    public void carryPayment(String payoutId, String paymentId, long amount, long fee) {
        var session = session(paymentId);
        var charge = JSON.createObjectNode().put("object", "charge").put("payment_intent", paymentId);
        charge.put("id", "ch_" + paymentId)
                .put("amount", session.get("amount_total").asLong())
                .put("currency", session.get("currency").asString());
        add(payoutId, transaction(payoutId, "charge", amount, fee), charge);
    }

    /** Every refund of a payment so far, each {@code amount} in the payout's currency. */
    public void carryRefunds(String payoutId, String paymentId, long amount) {
        refunds.values().stream()
                .filter(refund -> refund.path("payment_intent").asString("").equals(paymentId))
                .forEach(refund -> add(payoutId, transaction(payoutId, "refund", -amount, 0), refund.deepCopy()));
    }

    /** A dispute's funds, taken ({@code amount} below zero) or given back, with Stripe's fee for it. */
    public void carryDispute(String payoutId, ObjectNode dispute, long amount, long fee) {
        add(payoutId, transaction(payoutId, "adjustment", amount, fee), dispute);
    }

    /** The transfer made for one of our payouts to a host. */
    public void carryTransfer(String payoutId, String ourPayoutId) {
        var transfer = transfersFor(ourPayoutId).getFirst().deepCopy();
        add(payoutId, transaction(payoutId, "transfer", -transfer.get("amount").asLong(), 0), transfer);
    }

    /** A charge of Stripe's own. */
    public void carryFee(String payoutId, long amount) {
        add(payoutId, transaction(payoutId, "stripe_fee", -amount, 0), null);
    }

    /** An earlier payout our bank sent back. */
    public void carryReturned(String payoutId, String returnedId) {
        var returned = payouts.get(returnedId);
        add(
                payoutId,
                transaction(payoutId, "payout_failure", returned.get("amount").asLong(), 0),
                returned.deepCopy());
    }

    private ObjectNode transaction(String payoutId, String type, long amount, long fee) {
        var transaction = JSON.createObjectNode();
        transaction
                .put("id", id("txn_test_"))
                .put("object", "balance_transaction")
                .put("type", type);
        transaction.put("amount", amount).put("fee", fee).put("net", amount - fee);
        transaction.put("currency", payouts.get(payoutId).get("currency").asString());
        transaction
                .putArray("fee_details")
                .addObject()
                .put("type", "stripe_fee")
                .put("amount", fee);
        return transaction;
    }

    private void add(String payoutId, ObjectNode transaction, ObjectNode source) {
        if (source == null) {
            transaction.putNull("source");
        } else {
            transaction.set("source", source);
        }
        var payout = payouts.get(payoutId);
        payout.put(
                "amount", payout.get("amount").asLong() + transaction.get("net").asLong());
        carried.get(payoutId).add(transaction);
    }

    private ObjectNode session(String paymentId) {
        return sessions.values().stream().filter(paidBy(paymentId)).findFirst().orElseThrow();
    }

    private static Predicate<ObjectNode> paidBy(String paymentId) {
        return session -> session.path("payment_intent").path("id").asString("").equals(paymentId);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var path = exchange.getRequestURI().getPath();
            boolean post = exchange.getRequestMethod().equals("POST");
            var raw = post
                    ? new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                    : exchange.getRequestURI().getRawQuery();
            var asked = form(raw);
            if (!("Bearer " + SECRET_KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                answer(exchange, 401, error("api_key", "Invalid API Key provided"));
                return;
            }
            if (!post) {
                var found = read(path, asked);
                answer(exchange, found == null ? 404 : 200, found == null ? error("resource_missing", path) : found);
                return;
            }
            var key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
            var earlier = answered.get(key);
            if (earlier != null) {
                answer(exchange, 200, earlier);
                return;
            }
            var record = new LinkedHashMap<>(asked);
            record.put("path", path);
            posted.add(record);
            var made = make(path, asked);
            answered.put(key, made);
            answer(exchange, 200, made);
        }
    }

    private String read(String path, Map<String, String> asked) {
        if (path.startsWith("/v1/checkout/sessions/")) {
            var session = sessions.get(path.substring(path.lastIndexOf('/') + 1));
            return session == null ? null : session.toString();
        }
        if (path.equals("/v1/checkout/sessions")) {
            var payment = asked.get("payment_intent");
            return list(sessions, payment == null ? made(asked) : paidBy(payment));
        }
        if (path.equals("/v1/payouts")) {
            return list(payouts, made(asked));
        }
        if (path.equals("/v1/balance_transactions")) {
            var found = new LinkedHashMap<String, ObjectNode>();
            carried.get(asked.get("payout"))
                    .forEach(each -> found.put(each.get("id").asString(), each));
            return list(found, each -> true);
        }
        if (path.startsWith("/v1/accounts/")) {
            var account = accounts.get(path.substring(path.lastIndexOf('/') + 1));
            return account == null ? null : account.toString();
        }
        if (path.startsWith("/v1/transfers/")) {
            var transfer = transfers.get(path.substring(path.lastIndexOf('/') + 1));
            return transfer == null ? null : transfer.toString();
        }
        if (path.equals("/v1/transfers")) {
            var group = asked.get("transfer_group");
            return list(
                    transfers,
                    group == null
                            ? made(asked)
                            : transfer ->
                                    transfer.path("transfer_group").asString("").equals(group));
        }
        if (path.equals("/v1/refunds")) {
            var payment = asked.get("payment_intent");
            return list(
                    refunds,
                    payment == null
                            ? made(asked)
                            : refund ->
                                    refund.path("payment_intent").asString("").equals(payment));
        }
        return null;
    }

    private static Predicate<ObjectNode> made(Map<String, String> asked) {
        return object -> object.path("created").asLong() >= Long.parseLong(asked.get("created[gte]"))
                && (asked.containsKey("created[lt]")
                        ? object.path("created").asLong() < Long.parseLong(asked.get("created[lt]"))
                        : object.path("created").asLong() <= Long.parseLong(asked.get("created[lte]")));
    }

    private static String list(Map<String, ObjectNode> all, Predicate<ObjectNode> wanted) {
        var page = JSON.createObjectNode().put("object", "list").put("has_more", false);
        var data = page.putArray("data");
        all.values().stream().filter(wanted).forEach(data::add);
        return page.toString();
    }

    private String make(String path, Map<String, String> asked) {
        var made = JSON.createObjectNode();
        if (path.equals("/v1/checkout/sessions")) {
            long amount = Long.parseLong(asked.get("line_items[0][price_data][unit_amount]"));
            made.put("id", id("cs_test_")).put("object", "checkout.session").put("created", now());
            made.put("amount_subtotal", amount).put("amount_total", amount);
            made.put("currency", asked.get("line_items[0][price_data][currency]"));
            made.put("client_reference_id", asked.get("client_reference_id"));
            made.put("status", "open").put("payment_status", "unpaid").putNull("payment_intent");
            made.putNull("customer_details");
            made.put(
                    "url", "https://checkout.stripe.com/c/pay/" + made.get("id").asString());
            sessions.put(made.get("id").asString(), made);
            return made.toString();
        }
        if (path.equals("/v1/refunds")) {
            var session = session(asked.get("payment_intent"));
            long amount = Long.parseLong(asked.get("amount"));
            made.put("id", id("re_test_")).put("object", "refund").put("created", now());
            made.put("amount", amount).put("currency", session.get("currency").asString());
            made.put("payment_intent", asked.get("payment_intent")).put("status", "succeeded");
            made.putObject("metadata").put("receipt", asked.get("metadata[receipt]"));
            var charge = (ObjectNode) session.path("payment_intent").path("latest_charge");
            charge.put("amount_refunded", charge.get("amount_refunded").asLong() + amount);
            refunds.put(made.get("id").asString(), made);
            return made.toString();
        }
        if (path.equals("/v1/accounts")) {
            made.put("id", id("acct_test_")).put("object", "account").put("country", asked.get("country"));
            made.put("details_submitted", false).put("payouts_enabled", false);
            made.putObject("capabilities").put("transfers", "inactive");
            made.putObject("requirements").putArray("currently_due").add("external_account");
            accounts.put(made.get("id").asString(), made);
            return made.toString();
        }
        if (path.equals("/v1/account_links")) {
            return made.put("object", "account_link")
                    .put("url", "https://connect.stripe.com/setup/e/" + asked.get("account"))
                    .toString();
        }
        if (path.equals("/v1/transfers")) {
            made.put("id", id("tr_test_")).put("object", "transfer").put("created", now());
            made.put("amount", Long.parseLong(asked.get("amount"))).put("currency", asked.get("currency"));
            made.put("destination", asked.get("destination")).put("transfer_group", asked.get("transfer_group"));
            made.put("reversed", false);
            transfers.put(made.get("id").asString(), made);
            return made.toString();
        }
        throw new IllegalStateException("the fake Stripe doesn't make " + path);
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    private String id(String prefix) {
        return prefix + String.format("%012d", sequence.incrementAndGet());
    }

    private static String error(String code, String message) {
        var answer = JSON.createObjectNode();
        answer.putObject("error")
                .put("type", "invalid_request_error")
                .put("code", code)
                .put("message", message);
        return answer.toString();
    }

    private static Map<String, String> form(String raw) {
        var values = new LinkedHashMap<String, String>();
        if (raw == null || raw.isEmpty()) {
            return values;
        }
        for (var pair : raw.split("&")) {
            var parts = pair.split("=", 2);
            values.put(
                    URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return values;
    }

    private static void answer(HttpExchange exchange, int status, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
