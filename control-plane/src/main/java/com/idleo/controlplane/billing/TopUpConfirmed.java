package com.idleo.controlplane.billing;

import java.util.UUID;

/** A top-up was paid and its credit posted: published in that transaction, so the renter is told once (ADR 0026). */
public record TopUpConfirmed(UUID topUpId, UUID userId, long amountPaise) {}
