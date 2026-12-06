package com.idleo.controlplane.sessions;

import java.time.Instant;
import java.util.UUID;

/**
 * Some of a renter's finished sessions are about to lose their outputs (ADR 0026, ADR 0037): one event for all of a
 * renter's found at once.
 *
 * @param sessionId the one whose outputs go first
 * @param sessions how many, that one included
 * @param deletedFrom when the first are due to be deleted
 * @param keptDays how many days a session's outputs are kept
 */
public record OutputsExpiring(UUID renterId, UUID sessionId, int sessions, Instant deletedFrom, long keptDays) {}
