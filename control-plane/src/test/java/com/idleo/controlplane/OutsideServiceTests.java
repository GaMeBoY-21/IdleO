package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** A slow or failing service outside the cluster keeps its trouble to itself (ADR 0065). */
class OutsideServiceTests {

    private static final int AT_ONCE = 2;

    private final long[] now = {0};
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final OutsideService service =
            new OutsideService("partner", AT_ONCE, Duration.ofSeconds(15), meters, () -> now[0]);
    private final AtomicInteger sent = new AtomicInteger();

    private int call(int status) throws IOException, InterruptedException {
        return service.call(
                () -> {
                    sent.incrementAndGet();
                    return status;
                },
                answer -> answer >= 500);
    }

    private void failFiveTimes() throws IOException, InterruptedException {
        for (int n = 0; n < OutsideService.FAILURES; n++) {
            assertThat(call(503)).isEqualTo(503);
        }
    }

    @Test
    void oneThatKeepsFailingIsLeftAloneThenTriedByOneCall() throws Exception {
        failFiveTimes();
        assertThatThrownBy(() -> call(200)).isInstanceOf(OutsideService.Unavailable.class);
        assertThat(sent).hasValue(OutsideService.FAILURES);
        assertThat(meters.get("outside.paused").gauge().value()).isEqualTo(1);

        now[0] += Duration.ofSeconds(15).toNanos();
        assertThat(call(200)).isEqualTo(200);
        assertThat(call(200)).isEqualTo(200);
        assertThat(meters.get("outside.paused").gauge().value()).isZero();
    }

    @Test
    void aTryThatFailsPausesItAgain() throws Exception {
        failFiveTimes();
        now[0] += Duration.ofSeconds(15).toNanos();
        assertThat(call(503)).isEqualTo(503);
        assertThatThrownBy(() -> call(200)).isInstanceOf(OutsideService.Unavailable.class);
    }

    @Test
    void aRefusalIsAnAnswerNotAFailure() throws Exception {
        for (int n = 0; n < 4 * OutsideService.FAILURES; n++) {
            assertThat(call(400)).isEqualTo(400);
        }
        assertThat(sent).hasValue(4 * OutsideService.FAILURES);
    }

    @Test
    void aSlowOneHoldsOnlyItsOwnPlaces() throws Exception {
        var holding = new CountDownLatch(AT_ONCE);
        var answer = new CountDownLatch(1);
        var slow = new Thread[AT_ONCE];
        for (int n = 0; n < AT_ONCE; n++) {
            slow[n] = Thread.startVirtualThread(() -> {
                try {
                    service.call(
                            () -> {
                                holding.countDown();
                                answer.await();
                                return 200;
                            },
                            status -> false);
                } catch (IOException | InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
        holding.await();

        assertThatThrownBy(() -> call(200)).isInstanceOf(OutsideService.Unavailable.class);
        assertThat(sent).hasValue(0);

        answer.countDown();
        for (var thread : slow) {
            thread.join();
        }
        assertThat(call(200)).isEqualTo(200);
    }
}
