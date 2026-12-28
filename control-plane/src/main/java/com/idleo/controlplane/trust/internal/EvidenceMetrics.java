package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.AfterCommit;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.TimeGauge;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Our test jobs by what they came to ({@code passed}, {@code failed}, {@code no_answer}, or {@code refused} by the booking), and how
 * long the approved laptop that has waited longest has waited for its first (ADR 0093): a day, and the alert TestJobsStuck says
 * the account is out of credit, or the day's cap is too low for them.
 */
@Component
class EvidenceMetrics {

    private final MeterRegistry registry;
    private final AtomicReference<@Nullable Instant> longest = new AtomicReference<>();

    EvidenceMetrics(MeterRegistry registry, Clock clock) {
        this.registry = registry;
        TimeGauge.builder("trust.test.jobs.waiting", longest, TimeUnit.SECONDS, since -> {
                    var instant = since.get();
                    return instant == null
                            ? 0
                            : Duration.between(instant, Instant.now(clock)).toSeconds();
                })
                .description("How long the approved laptop that has waited longest has waited for its first test job")
                .register(registry);
    }

    void testJob(String outcome) {
        AfterCommit.run(
                () -> registry.counter("trust.test.jobs", "outcome", outcome).increment());
    }

    void waiting(@Nullable Instant since) {
        longest.set(since);
    }
}
