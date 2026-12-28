package com.idleo.controlplane.hosts;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What GPU ran a session, for the renter's view (ADR 0019): its model and memory, never the
 * host's identity or owner.
 */
public interface HostGpus {

    /** A GPU's model and memory. */
    record Gpu(String model, int vramMb) {}

    /** The GPU {@code gpuUuid} of host {@code hostId}, as its agent last reported it; empty if unknown. */
    default Optional<Gpu> gpu(UUID hostId, String gpuUuid) {
        return Optional.ofNullable(
                reportedBy(List.of(hostId)).getOrDefault(hostId, Map.of()).get(gpuUuid));
    }

    /** That GPU's NVIDIA driver, as its agent last reported it; empty if unknown. */
    default Optional<String> driverVersion(UUID hostId, String gpuUuid) {
        return Optional.empty();
    }

    /** Every GPU these hosts' agents have reported, by host and then the GPU's uuid. */
    Map<UUID, Map<String, Gpu>> reportedBy(Collection<UUID> hostIds);

    /**
     * The host's largest reported GPU that may host ({@link GpuCards}) and isn't gone (ties by uuid): the one a session would run on. Empty before its
     * agent has reported one (ADR 0023).
     */
    Optional<Gpu> largest(UUID hostId);
}
