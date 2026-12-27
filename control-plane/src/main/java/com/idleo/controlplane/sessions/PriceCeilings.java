package com.idleo.controlplane.sessions;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Problem;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The price ceiling of a booking that leaves it out (ADR 0021): the highest price among the GPUs that fit right now,
 * by the scheduler's own filters. Declared here and implemented by scheduling, which owns those filters, so the
 * dependency never points from sessions to scheduling (ADR 0015). Booking and its quote both use {@link #ceiling}.
 */
public interface PriceCeilings {

    /**
     * The highest price, as this renter would pay it ({@code terms}), among the free GPUs that have what the job needs and may
     * be offered to them; empty if none.
     */
    Optional<HourlyPrice> highestFitting(UUID renterId, GpuNeeds needs, RenterTerms terms);

    /** The renter's maximum price if they gave one; otherwise the server's, or no-gpu-free when no GPU fits now. */
    default HourlyPrice ceiling(UUID renterId, @Nullable HourlyPrice requested, GpuNeeds needs, RenterTerms terms) {
        if (requested != null) {
            return requested;
        }
        return highestFitting(renterId, needs, terms)
                .orElseThrow(
                        () -> ApiProblem.of(
                                Problem.NO_GPU_FREE,
                                "No GPU with at least " + needs.vramMb() + " MB of memory, on a host with "
                                        + needs.diskMb() + " MB of disk free for your files"
                                        + (needs.cudaNeeded() == null
                                                ? ""
                                                : ", and a driver for CUDA " + needs.cudaNeeded())
                                        + (terms.hostsIn() == HostsIn.ANYWHERE ? "" : ", where you chose,")
                                        + ", is free right now, so there's no price to set a ceiling from. Nothing was created."));
    }
}
