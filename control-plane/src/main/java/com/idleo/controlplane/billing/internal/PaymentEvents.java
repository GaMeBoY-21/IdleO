package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.LogText;
import java.sql.Timestamp;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * What a payment provider's webhooks do (ADR 0039, ADR 0066), whoever sent them, once their signature has been checked:
 * each event is handled once, by the provider's own event id, and then recorded. Handling one is safe to repeat: the credit
 * posts once by its payment's id, refunds and disputes move forward only, and an event that couldn't be handled isn't
 * recorded, so the provider's retry does it.
 */
@Service
class PaymentEvents {

    private static final Logger log = LoggerFactory.getLogger(PaymentEvents.class);

    private final TopUps topUps;
    private final CreditRefunds refunds;
    private final Chargebacks chargebacks;
    private final JdbcClient jdbc;
    private final Clock clock;

    PaymentEvents(TopUps topUps, CreditRefunds refunds, Chargebacks chargebacks, JdbcClient jdbc, Clock clock) {
        this.topUps = topUps;
        this.refunds = refunds;
        this.chargebacks = chargebacks;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The body isn't one of the provider's events. */
    static final class Unreadable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unreadable(String message) {
            super(message);
        }
    }

    /** An event, and the provider's ids it names. */
    record Event(
            String id,
            String type,
            @Nullable String paymentId,
            @Nullable String orderId,
            @Nullable String refundId,
            @Nullable String disputeId) {}

    /** Handles the event unless it was already, then records it. */
    void once(Event event, Runnable handling) {
        if (seen(event.id())) {
            log.info("Payment event {} ({}) was handled already", LogText.of(event.id()), LogText.of(event.type()));
            return;
        }
        handling.run();
        record(event);
    }

    /**
     * A capture: {@code fromEvent} says which payment, and what's credited is the payment as the provider's API has it now,
     * checked as one brought by the browser is.
     */
    void captured(PaymentProvider provider, PaymentProvider.Payment fromEvent) {
        var orderId = fromEvent.orderId();
        var topUp = orderId == null ? null : topUps.byOrder(orderId).orElse(null);
        if (topUp == null || topUp.provider() != provider.by()) {
            // Not one of ours (a payment on the provider's own page, say): the reconciliation lists it as missing here.
            log.warn("{} payment {} is for order {}, which isn't a top-up", provider.title(), fromEvent.id(), orderId);
            return;
        }
        PaymentProvider.Payment fetched;
        try {
            fetched = provider.fetchPayment(fromEvent.id());
        } catch (PaymentProvider.Refused e) {
            log.error("{} doesn't know payment {}, which its own event named", provider.title(), fromEvent.id());
            return;
        }
        try {
            topUps.credit(topUp, withCard(fetched, fromEvent), "webhook");
        } catch (ApiProblem refused) {
            // Logged and counted as a mismatch where it was found; the event is still handled, so the provider stops.
            log.error("{} payment {} wasn't credited: {}", provider.title(), fetched.id(), refused.getMessage());
        }
    }

    /** Razorpay's fetch carries no card entity unless asked; its event has the network and last four digits. */
    private static PaymentProvider.Payment withCard(
            PaymentProvider.Payment fetched, PaymentProvider.Payment fromEvent) {
        if (fetched.cardLast4() != null || fromEvent.cardLast4() == null) {
            return fetched;
        }
        return new PaymentProvider.Payment(
                fetched.id(),
                fetched.amount(),
                fetched.tax(),
                fetched.currency(),
                fetched.status(),
                fetched.orderId(),
                fetched.method(),
                fetched.captured(),
                fetched.amountRefunded(),
                fromEvent.cardNetwork(),
                fromEvent.cardLast4(),
                fetched.vpa(),
                fetched.errorDescription(),
                fetched.buyer(),
                fetched.createdAt());
    }

    void failed(PaymentProvider.Payment payment) {
        if (payment.orderId() == null) {
            return;
        }
        topUps.byOrder(payment.orderId())
                .ifPresent(topUp -> topUps.failed(topUp, payment.id(), payment.method(), payment.errorDescription()));
    }

    /** A refund's outcome: the refund's own status decides, so an event out of order changes nothing final. */
    void refunded(PaymentProvider.Refund refund) {
        refunds.fromWebhook(refund.id(), refund.receipt(), refund.status());
    }

    void disputed(PaymentProvider.Dispute dispute) {
        chargebacks.fromWebhook(dispute);
    }

    private boolean seen(String eventId) {
        return jdbc.sql("select exists (select 1 from billing.payment_events where event_id = :id)")
                .param("id", eventId)
                .query(Boolean.class)
                .single();
    }

    private void record(Event event) {
        jdbc.sql("""
                        insert into billing.payment_events
                            (event_id, event, payment_id, order_id, refund_id, dispute_id, received_at)
                        values (:eventId, :event, :paymentId, :orderId, :refundId, :disputeId, :now)
                        on conflict (event_id) do nothing
                        """)
                .param("eventId", event.id())
                .param("event", event.type())
                .param("paymentId", event.paymentId())
                .param("orderId", event.orderId())
                .param("refundId", event.refundId())
                .param("disputeId", event.disputeId())
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }
}
