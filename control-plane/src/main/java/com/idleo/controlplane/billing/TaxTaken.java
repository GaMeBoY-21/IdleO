package com.idleo.controlplane.billing;

import java.time.Instant;
import java.util.UUID;

/**
 * The tax deducted from a host owner's payouts, for their earnings page's line of what's left (ADR 0107). Billing declares
 * it and the payouts module implements it, as payouts depends on billing and not the other way round.
 */
public interface TaxTaken {

    /** Tax deducted on payouts made to them from {@code from} up to {@code to} that weren't returned, in minor units. */
    long deducted(UUID userId, Instant from, Instant to);
}
