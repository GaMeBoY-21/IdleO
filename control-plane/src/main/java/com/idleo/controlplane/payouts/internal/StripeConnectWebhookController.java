package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.OpenDuringMaintenance;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.billing.StripeApi;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stripe's webhooks about hosts' connected accounts (ADR 0066; https://docs.stripe.com/connect/webhooks), with no sign-in but
 * {@code Stripe-Signature} under that endpoint's own secret, checked over the raw body before it's read. An {@code
 * account.updated} has us ask Stripe how the account stands; nothing in the event itself is believed or kept but its ids.
 */
@RestController
class StripeConnectWebhookController {

    /** Far above any event we ask for. */
    static final int MAX_BODY_BYTES = 256 * 1024;

    private static final Logger log = LoggerFactory.getLogger(StripeConnectWebhookController.class);

    private final StripeApi stripe;
    private final ConnectedAccounts accounts;
    private final PayoutsMetrics metrics;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    StripeConnectWebhookController(
            StripeApi stripe, ConnectedAccounts accounts, PayoutsMetrics metrics, JdbcClient jdbc, Clock clock) {
        this.stripe = stripe;
        this.accounts = accounts;
        this.metrics = metrics;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @OpenDuringMaintenance
    @PostMapping("/v1/payouts/stripe/webhook")
    @ResponseStatus(HttpStatus.OK)
    void receive(HttpServletRequest request) throws IOException {
        byte[] body;
        try (var in = request.getInputStream()) {
            body = in.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (body.length > MAX_BODY_BYTES) {
            throw ApiProblem.of(Problem.REQUEST_TOO_LARGE, "A Stripe event is at most 256 KiB.");
        }
        if (!stripe.connectSigned(body, request.getHeader("Stripe-Signature"))) {
            metrics.signatureFailed();
            log.warn("Refused a Stripe webhook about an account whose signature doesn't check out");
            throw ApiProblem.of(Problem.UNAUTHENTICATED, "This call must carry Stripe's signature.");
        }
        JsonNode event;
        try {
            event = json.readTree(body);
        } catch (RuntimeException e) {
            throw ApiProblem.of(Problem.MALFORMED_REQUEST, "The body isn't a Stripe event.");
        }
        var id = StripeApi.optional(event, "id");
        var type = StripeApi.optional(event, "type");
        if (id == null || type == null) {
            throw ApiProblem.of(Problem.MALFORMED_REQUEST, "The body isn't a Stripe event.");
        }
        boolean seen = jdbc.sql("select exists (select 1 from payouts.events where event_id = :id)")
                .param("id", id)
                .query(Boolean.class)
                .single();
        if (seen) {
            return;
        }
        var account = StripeApi.optional(event.path("data").path("object"), "id");
        if (type.equals("account.updated") && account != null) {
            try {
                accounts.changed(account);
            } catch (PayoutProvider.Refused refused) {
                log.error("Stripe doesn't know an account its own event named: {}", refused.getMessage());
            }
        }
        jdbc.sql("""
                        insert into payouts.events (event_id, event, received_at) values (:id, :event, :now)
                        on conflict (event_id) do nothing
                        """)
                .param("id", id)
                .param("event", type)
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }
}
