package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.OpenDuringMaintenance;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.billing.StripeApi;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stripe's payment webhooks (ADR 0066; https://docs.stripe.com/webhooks), with no sign-in but {@code Stripe-Signature},
 * checked over the raw body before it's read at all, and only while it's fresh. Each event is handled once, by its id; a
 * repeat, or one that changes nothing, still answers 200, so Stripe stops retrying.
 */
@RestController
class StripeWebhookController {

    /** Far above any event we ask for. */
    static final int MAX_BODY_BYTES = 256 * 1024;

    private static final Logger log = LoggerFactory.getLogger(StripeWebhookController.class);

    private final StripeApi stripe;
    private final StripeEvents events;
    private final PaymentMetrics metrics;

    StripeWebhookController(StripeApi stripe, StripeEvents events, PaymentMetrics metrics) {
        this.stripe = stripe;
        this.events = events;
        this.metrics = metrics;
    }

    @OpenDuringMaintenance
    @PostMapping("/v1/payments/stripe/webhook")
    @ResponseStatus(HttpStatus.OK)
    void receive(HttpServletRequest request) throws IOException {
        byte[] body;
        try (var in = request.getInputStream()) {
            body = in.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (body.length > MAX_BODY_BYTES) {
            throw ApiProblem.of(Problem.REQUEST_TOO_LARGE, "A Stripe event is at most 256 KiB.");
        }
        if (!stripe.paymentsSigned(body, request.getHeader("Stripe-Signature"))) {
            metrics.signatureFailed("webhook");
            log.warn("Refused a Stripe webhook whose signature doesn't check out");
            throw ApiProblem.of(Problem.UNAUTHENTICATED, "This call must carry Stripe's signature.");
        }
        try {
            events.handle(body);
        } catch (PaymentEvents.Unreadable unreadable) {
            throw ApiProblem.of(Problem.MALFORMED_REQUEST, "The body isn't a Stripe event.");
        }
    }
}
