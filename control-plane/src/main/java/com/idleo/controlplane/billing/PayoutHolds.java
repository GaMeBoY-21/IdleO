package com.idleo.controlplane.billing;

import java.util.UUID;

/**
 * A session's host earnings are held from payout while a report about it is open (ADR 0028), and a laptop's while an admin
 * decides about it (ADR 0093): shown on the owner's earnings, and skipped by payouts. The trust module
 * places and ends holds, each inside its own database transaction.
 */
public interface PayoutHolds {

    /** Holds the session's host earnings for this report. Holding again for the same report changes nothing. */
    void hold(UUID disputeId, UUID sessionId);

    /** Ends the hold this report placed, if it's still on. */
    void release(UUID disputeId);

    /**
     * Holds everything this laptop has earned and not been paid, and what it earns from now, while an admin decides about it
     * (ADR 0093). {@code reviewId} is what they decide. Holding again for the same review changes nothing.
     */
    void holdHost(UUID reviewId, UUID hostId);

    /** Ends the hold on a laptop this review placed, if it's still on. */
    void releaseHost(UUID reviewId);
}
