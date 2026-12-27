package com.idleo.controlplane.sessions;

import com.idleo.controlplane.HourlyPrice;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Renting the very laptop a renter picked from the list (ADR 0087): that one, at the price they saw, or a refusal that says
 * what changed; never another in its place. Declared here and implemented by scheduling, which owns the list and the offers
 * (as {@link PriceCeilings}). Booking calls the three in order, in its own transaction.
 */
public interface PickedGpus {

    /** The laptop picked, as it is now: its price in the renter's currency. */
    record Picked(UUID hostId, String model, int vramMb, HourlyPrice price) {}

    /**
     * Holds the laptop's row until the transaction ends, waiting for whoever holds it: of two renters after one laptop, the
     * second goes on only when the first is done.
     */
    void hold(UUID gpu);

    /**
     * The laptop, if this renter can have it now at {@code shown}; refused otherwise: {@code not-found}, {@code own-gpu},
     * {@code gpu-gone}, {@code gpu-cannot-run} or {@code gpu-price-changed}.
     */
    Picked check(UUID renterId, UUID gpu, @Nullable HourlyPrice shown, GpuNeeds needs, RenterTerms terms);

    /** Offers the new session to the laptop it picked, with the hold taken: the booking fails whole if it can't be. */
    void offer(UUID sessionId, UUID hostId);
}
