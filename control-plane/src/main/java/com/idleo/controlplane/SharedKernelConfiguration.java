package com.idleo.controlplane;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The shared kernel's beans. Every module takes "now" from this one clock, never from the system, and it ticks in
 * microseconds: PostgreSQL keeps a time to the microsecond, so a "now" with nanoseconds would read back as another
 * time than the one written.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({LegalSettings.class, RetentionPeriods.class})
class SharedKernelConfiguration {

    /** What a {@code timestamptz} keeps. */
    static final Duration STORED_PRECISION = Duration.ofNanos(1000);

    @Bean
    Clock clock(@Value("${e2e.clock-file:}") String clockFile) {
        return asStored(clockFile.isBlank() ? Clock.systemUTC() : new OffsetFileClock(Path.of(clockFile)));
    }

    @Bean
    IdTokenClock idTokenClock(Clock clock, @Value("${e2e.clock-file:}") String clockFile) {
        return new IdTokenClock(clockFile.isBlank() ? clock : asStored(Clock.systemUTC()));
    }

    /** {@code base}, ticking only as finely as PostgreSQL keeps a time; tests' clocks tick the same way. */
    static Clock asStored(Clock base) {
        return Clock.tick(base, STORED_PRECISION);
    }
}
