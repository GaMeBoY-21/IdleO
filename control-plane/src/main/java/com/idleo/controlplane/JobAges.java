package com.idleo.controlplane;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * How long ago each scheduled task that nobody would miss at once last worked: {@code tasks.age}, by {@code task}, the
 * seconds since this instance last finished it (since it was registered, before its first run). The alert takes the
 * least across instances, since any one of them doing the work is enough.
 */
@Component
public class JobAges {

    private final Map<String, Instant> lastSuccess = new ConcurrentHashMap<>();
    private final MeterRegistry registry;
    private final Clock clock;

    JobAges(MeterRegistry registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
    }

    /** Starts {@code task}'s age at zero. */
    public void register(String task) {
        succeeded(task);
        Gauge.builder("tasks.age", this, ages -> ages.seconds(task))
                .tag("task", task)
                .baseUnit("seconds")
                .description("Seconds since this instance last finished the task")
                .register(registry);
    }

    /** {@code task} finished, or found nothing to do. */
    public void succeeded(String task) {
        lastSuccess.put(task, Instant.now(clock));
    }

    private double seconds(String task) {
        return Duration.between(lastSuccess.get(task), Instant.now(clock)).toMillis() / 1000.0;
    }
}
