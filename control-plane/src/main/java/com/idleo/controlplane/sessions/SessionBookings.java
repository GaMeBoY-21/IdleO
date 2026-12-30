package com.idleo.controlplane.sessions;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Money;
import gpu.agent.v1.Session.SessionSpec;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What the scheduler may read and change about a session while booking it (ADR 0015). Every change is a
 * transition of the session state machine, runs only inside the caller's transaction, and returns false,
 * changing nothing, if the session isn't in a state that allows it.
 */
public interface SessionBookings {

    /**
     * What a session needs from a host, and what the renter will pay.
     *
     * @param maxPrice the most an hour, and {@code maxSpend} the most in all, in the renter's currency
     * @param terms the quote the booking locked, and where its host may be (ADR 0066)
     * @param attempt the attempt being booked: 1, and one more after each lost host
     * @param spec what it runs, as the agent's Offer and StartSession carry it
     * @param vramNeededMb the least GPU memory: what the job needs, or, once a laptop its renter picked was lost, the memory
     *     class of that one's GPU (ADR 0087)
     * @param diskNeededMb the free disk a host needs for its uploaded inputs and scratch disk, with a margin
     * @param cudaNeeded the CUDA version the renter's own image needs ({@code 12.4}, ADR 0042): only a host whose GPU's
     *     driver runs it is offered the session; null when it says none, and for every other session
     * @param secrets the job names secrets (ADR 0088), which only a laptop whose app gives them can run
     * @param memoryNeededMb the least memory a laptop must lend it: the template's, or, for a job that moves, what its first
     *     laptop gave it
     */
    record BookingRequest(
            UUID sessionId,
            UUID renterId,
            String state,
            int version,
            int attempt,
            SessionSpec spec,
            int vramNeededMb,
            int diskNeededMb,
            HourlyPrice maxPrice,
            Money maxSpend,
            RenterTerms terms,
            @org.jspecify.annotations.Nullable String cudaNeeded,
            boolean secrets,
            int memoryNeededMb,
            boolean pieces) {

        /** A first booking of a job that runs in no less than its spec's memory. */
        public BookingRequest(
                UUID sessionId,
                UUID renterId,
                String state,
                int version,
                int attempt,
                SessionSpec spec,
                int vramNeededMb,
                int diskNeededMb,
                HourlyPrice maxPrice,
                Money maxSpend,
                RenterTerms terms,
                @org.jspecify.annotations.Nullable String cudaNeeded,
                boolean secrets) {
            this(
                    sessionId,
                    renterId,
                    state,
                    version,
                    attempt,
                    spec,
                    vramNeededMb,
                    diskNeededMb,
                    maxPrice,
                    maxSpend,
                    terms,
                    cudaNeeded,
                    secrets,
                    spec.getMemoryMb(),
                    false);
        }
    }

    Optional<BookingRequest> bookingRequest(UUID sessionId);

    /**
     * REQUESTED to MATCHED on {@code hostId}, if the session is still at {@code version}: at {@code price} in the renter's
     * currency, which is {@code hostPrice} in the host's; its job gets {@code memoryMb} of that laptop's memory.
     */
    boolean match(
            UUID sessionId, int expectedVersion, UUID hostId, HourlyPrice price, HourlyPrice hostPrice, int memoryMb);

    /**
     * MATCHED to PROVISIONING: the host's agent accepted the offer to run the session on {@code gpuUuid}. In
     * the same transaction, the attempt is recorded and its StartSession queued for the host (ADR 0016).
     */
    boolean offerAccepted(UUID sessionId, String gpuUuid);

    /**
     * The booking's own match offered it a host, so a matching one was free when it was booked: only such sessions count
     * towards the objective for the wait for a GPU (ADR 0076). Within the match's transaction; once set, it stays.
     */
    void hostFreeAtBooking(UUID sessionId);

    /** Whether its renter picked the laptop it runs on (ADR 0087), which its first attempt is offered to and no other. */
    boolean picked(UUID sessionId);

    /** MATCHED back to REQUESTED: the host declined or let the offer expire. */
    boolean offerDeclined(UUID sessionId, String reason);

    /** REQUESTED or MATCHED to NO_HOST_FREE. */
    boolean noHostFree(UUID sessionId, String reason);

    /** REQUESTED to CANCELLED by the system, for example when the renter's credit no longer covers the hold. */
    boolean cancel(UUID sessionId, String reason);

    /** A session waiting in REQUESTED for the re-match loop, since {@code since}. */
    record AwaitingRematch(UUID sessionId, Instant since) {}

    /**
     * Sessions the re-match loop tries: being matched again after a lost host (attempt 2 or later), and first attempts
     * still REQUESTED well after they were requested, which missed their match (presence couldn't be read).
     */
    List<AwaitingRematch> awaitingRematch();

    /**
     * Whether the session has run (it has a minute 0). A session that ran keeps its hold to the end, when metering
     * settles and releases it (ADR 0017); one that never ran has its hold released by whoever ends it.
     */
    boolean hasRun(UUID sessionId);

    /** The hosts among {@code hostIds} that have a live session. */
    Set<UUID> hostsWithLiveSessions(Collection<UUID> hostIds);

    /** Every host with a live session. */
    Set<UUID> hostsWithLiveSessions();
}
