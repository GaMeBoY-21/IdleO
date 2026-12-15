package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

/** Every "now" is one PostgreSQL can keep as it is: the clock ticks in microseconds. */
class ClockPrecisionTests {

    @Test
    void theClockDropsWhatPostgresCantKeep() {
        var base = Clock.fixed(Instant.parse("2026-12-15T06:28:12.982615522Z"), ZoneOffset.UTC);

        assertThat(SharedKernelConfiguration.asStored(base).instant())
                .isEqualTo(Instant.parse("2026-12-15T06:28:12.982615Z"));
    }

    @Test
    void theApplicationsClockTicksInMicroseconds() {
        var clock = new SharedKernelConfiguration().clock("");
        var idTokens = new SharedKernelConfiguration().idTokenClock(clock, "");

        for (int i = 0; i < 1000; i++) {
            assertMicroseconds(clock.instant());
            assertMicroseconds(idTokens.clock().instant());
        }
        assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
    }

    @Test
    void theTestsClockTicksInMicrosecondsHoweverFarItsMoved() {
        var clock = new MutableClock();
        clock.advance(Duration.ofNanos(1_999));

        for (int i = 0; i < 1000; i++) {
            assertMicroseconds(clock.instant());
        }
    }

    private static void assertMicroseconds(Instant now) {
        assertThat(now).isEqualTo(now.truncatedTo(ChronoUnit.MICROS));
    }
}
