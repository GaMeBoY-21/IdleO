package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.idleo.controlplane.HangingServer;
import com.idleo.controlplane.Paise;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Razorpay takes the connection and never answers, or stops halfway (ADR 0072): a top-up's order fails at the timeout as
 * one Razorpay can't be reached, which TopUps turns into payments-unavailable before any row of ours is written.
 */
class RazorpayHangTests {

    private static final Duration TIMEOUT = Duration.ofMillis(400);

    private static RazorpayClient client(HangingServer server) {
        return new RazorpayClient(
                new RazorpayProperties(server.url(), "rzp_test_hanging", "secret", null, null, null, TIMEOUT),
                HangingServer.outsideServices(Duration.ofMinutes(1)));
    }

    private static void ordersFailAtTheTimeout(HangingServer server) {
        var razorpay = client(server);
        long start = System.nanoTime();
        assertThatThrownBy(() -> razorpay.order(UUID.randomUUID(), Paise.of(10_000), "tu_hanging", false))
                .isInstanceOf(PaymentProvider.Unreachable.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        assertThat(server.received()).startsWith("POST /v1/orders ");
    }

    @Test
    void anOrderRazorpayNeverAnswersFailsAtTheTimeout() throws Exception {
        try (var server = HangingServer.silent()) {
            ordersFailAtTheTimeout(server);
        }
    }

    @Test
    void anOrderWhoseAnswerStopsHalfwayFailsAtTheTimeout() throws Exception {
        try (var server = HangingServer.stopsAfterTheHeaders()) {
            ordersFailAtTheTimeout(server);
        }
    }
}
