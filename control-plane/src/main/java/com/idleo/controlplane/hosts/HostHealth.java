package com.idleo.controlplane.hosts;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** How a laptop's GPU is doing, from its own latest measurement (ADR 0107). */
public interface HostHealth {

    /**
     * @param verdict {@code healthy}, {@code heat}, {@code battery}, {@code power_limit}, {@code other_program}, {@code
     *     old_driver}, {@code slow} or {@code unknown} (nothing to compare with)
     * @param note the verdict in plain words, with what to do
     */
    record HealthMeasurement(
            Instant measuredAt,
            int firstMinuteGflops,
            int steadyGflops,
            int maxTempC,
            int steadyClockMhz,
            @Nullable Integer powerW,
            @Nullable Integer powerLimitW,
            String verdict,
            String note) {}

    Optional<HealthMeasurement> latest(UUID hostId);
}
