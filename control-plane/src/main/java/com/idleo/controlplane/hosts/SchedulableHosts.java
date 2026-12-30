package com.idleo.controlplane.hosts;

import com.idleo.controlplane.HourlyPrice;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** What the scheduler needs from hosts (ADR 0015). */
public interface SchedulableHosts {

    /**
     * An active host listed for batch work, and the GPU a session would run on: its largest reported GPU
     * that may host ({@link GpuCards}) and isn't gone (ties by uuid).
     *
     * @param price its price an hour, in its owner's currency (ADR 0066)
     * @param country its owner's country: for matching, and shown in the list of GPUs where enough laptops share it
     * @param keepFreeMb the disk its owner keeps free for themselves, in MB (ADR 0023)
     * @param paused its owner paused it, and the pause hasn't ended: no new offers
     * @param reliability its host score's reliability, 0 to 1; 0.5 until it has one
     * @param bandwidth its line's speed against the fleet's 90th percentile, 0 to 1; 0.5 until its speed is measured
     * @param gpuDriverVersion that GPU's NVIDIA driver, as its agent reported it ({@code 572.16}); null if it hasn't
     * @param testRenterId the one account it may be offered to: our own test machine's (ADR 0069), or, on a new laptop
     *     waiting for its first test job, the one that books those (ADR 0093); null for a host open to renters
     * @param ownerId whose it is: never offered to them, and never shown to a renter
     * @param listingId its name in the list of GPUs (ADR 0087), which leads back to nobody
     * @param facts what else the list says about it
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
            @Nullable String gpuDriverVersion,
            @Nullable UUID testRenterId,
            UUID ownerId,
            UUID listingId,
            Facts facts) {

        /**
         * Whether this renter's jobs may run on it: on a host open to renters anyone's but its owner's, on any other one
         * account's. Renting one's own laptop would be paying oneself to look busy (ADR 0087).
         */
        public boolean openTo(@Nullable UUID renterId) {
            return testRenterId == null ? !ownerId.equals(renterId) : testRenterId.equals(renterId);
        }
    }

    /**
     * What the list of GPUs says about a laptop besides what matching needs (ADR 0087). Null is what its app didn't report or
     * nothing has measured: shown as that, never guessed.
     *
     * @param jobMemoryMb the most of its memory its owner lets one job use: a job that needs more can't run there
     * @param diskMb the size of the disk jobs use; how much is free comes with each heartbeat
     * @param cudaVersion the newest CUDA its driver runs ({@code 12.9})
     * @param gflops how fast its GPU calculates, when that was measured and is believed
     * @param reliability good, fair or new
     * @param takesSecrets whether its app gives a job the renter's secrets (ADR 0088)
     * @param linuxMemoryMb the memory its jobs' Linux side has; null from an app too old to say
     * @param diskLimitGb the most disk its owner lets that side use; null from an app too old to say
     * @param takesPieces whether its app copies files while they're uploaded (ADR 0104)
     */
    record Facts(
            @Nullable String cpu,
            @Nullable Integer cpuCores,
            @Nullable Integer memoryMb,
            @Nullable Integer jobMemoryMb,
            @Nullable Integer diskMb,
            @Nullable String cudaVersion,
            @Nullable Integer uploadKbps,
            @Nullable Integer downloadKbps,
            @Nullable Integer gflops,
            @Nullable Instant measuredAt,
            String reliability,
            boolean takesSecrets,
            @Nullable Integer linuxMemoryMb,
            @Nullable Integer diskLimitGb,
            boolean takesPieces) {

        /** A laptop that has reported nothing and has no history. */
        public static final Facts NONE =
                new Facts(null, null, null, null, null, null, null, null, null, null, "new", false, null, null, false);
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

    /**
     * The same for a laptop its renter picked (ADR 0087), waiting for whoever holds the row: of two renters after one laptop,
     * the second looks at it only once the first is done, and then sees it taken. False if it isn't active any more.
     */
    boolean lockForPick(UUID hostId);

    /** The laptop with this name in the list, whatever its state; empty for a name nothing has. */
    Optional<UUID> byListing(UUID listingId);
}
