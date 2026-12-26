package com.idleo.controlplane.billing;

import java.util.UUID;

/**
 * Free credit was added to someone's account by an admin, or with the invite they used (ADR 0083): published in the
 * transaction that posted it, so they're told once.
 *
 * @param minorUnits of the account's own currency
 */
public record FreeCreditAdded(UUID grantId, UUID userId, long minorUnits) {}
