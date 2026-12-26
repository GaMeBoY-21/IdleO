package com.idleo.controlplane.hosts;

import com.idleo.controlplane.HourlyPrice;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** What the scheduler needs from hosts (ADR 0015). */
public interface SchedulableHosts {

    /**
     * An active host listed for batch work, and the GPU a session would run on: its largest reported GPU
     * that may host ({@link GpuCards}) and isn't gone (ties by uuid).
     *
     * @param price its price an hour, in its owner's currency (ADR 0066)
     * @param country its owner's country: for matching only, never shown to a renter
     * @param keepFreeMb the disk its owner keeps free for themselves, in MB (ADR 0023)
     * @param paused its owner paused it, and the pause hasn't ended: no new offers
     * @param reliability its host score's reliability, 0 to 1; 0.5 until it has one
     * @param bandwidth its line's speed against the fleet's 90th percentile, 0 to 1; 0.5 until its speed is measured
     * @param gpuDriverVersion that GPU's NVIDIA driver, as its agent reported it ({@code 572.16}); null if it hasn't
     * @param testRenterId the one account our own test machine may be offered to (ADR 0069); null for every real host
     */
    record Candidate(
            UUID hostId,
            HourlyPrice price,
            String country,
            int gpuTempCapC,
            String gpuUuid,
            int gpuVramMb,
            String gpuModel,
            int keepFreeMb,
            boolean paused,
            double reliability,
            double bandwidth,
            @org.jspecify.annotations.Nullable String gpuDriverVersion,
            @org.jspecify.annotations.Nullable UUID testRenterId) {

        /** Whether this renter's jobs may run on it: anyone's on a real host, one account's on our test machine. */
        public boolean openTo(@org.jspecify.annotations.Nullable UUID renterId) {
            return testRenterId == null || testRenterId.equals(renterId);
        }
    }

    /**
     * Every active host listed for batch work that has a GPU, at any price and GPU size. The one query behind matching,
     * quotes and availability (ADR 0019), so they never disagree about prices.
     */
    List<Candidate> listedForBatch();

    /** The same, of these hosts only. */
    List<Candidate> listedForBatch(Collection<UUID> hostIds);

    /**
     * Locks the host's row for the rest of the caller's transaction, if it's still active and no other
     * booking holds it; false, without waiting, otherwise ({@code FOR UPDATE SKIP LOCKED}).
     */
    boolean lockForBooking(UUID hostId);
}
