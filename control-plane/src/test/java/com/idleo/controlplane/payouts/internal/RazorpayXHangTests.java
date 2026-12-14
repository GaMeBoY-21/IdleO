package com.idleo.controlplane.payouts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.idleo.controlplane.HangingServer;
import com.idleo.controlplane.Paise;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * RazorpayX takes the connection and never answers, or stops halfway (ADR 0072). The payout may have been made, so it fails
 * as unreachable, which leaves our payout created to be sent again; the request carried the payout's id as its idempotency
 * key, so sending it again can't pay twice.
 */
class RazorpayXHangTests {

    private static final Duration TIMEOUT = Duration.ofMillis(400);

    private static void payoutFailsAtTheTimeoutWithItsKey(HangingServer server) {
        var razorpayx = new RazorpayXClient(
                new RazorpayXProperties(server.url(), "rzp_test_hanging", "secret", null, "2323230000000000", TIMEOUT),
                HangingServer.outsideServices(Duration.ofMinutes(1)));
        var payoutId = UUID.randomUUID().toString();

        long start = System.nanoTime();
        assertThatThrownBy(() -> razorpayx.createPayout(payoutId, "fa_hanging", Paise.of(80_000)))
                .isInstanceOf(PayoutProvider.Unreachable.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        assertThat(server.received().toLowerCase(java.util.Locale.ROOT))
                .contains("x-payout-idempotency: " + payoutId.toLowerCase(java.util.Locale.ROOT));
    }

    @Test
    void aPayoutRazorpayXNeverAnswersFailsAtTheTimeoutAndCarriedItsKey() throws Exception {
        try (var server = HangingServer.silent()) {
            payoutFailsAtTheTimeoutWithItsKey(server);
        }
    }

    @Test
    void aPayoutWhoseAnswerStopsHalfwayFailsAtTheTimeoutAndCarriedItsKey() throws Exception {
        try (var server = HangingServer.stopsAfterTheHeaders()) {
            payoutFailsAtTheTimeoutWithItsKey(server);
        }
    }
}
