package com.idleo.controlplane.trust;

import java.util.UUID;

/**
 * A renter's session is worth a rating and they haven't given one (ADR 0028's addendum): the one reminder email, an hour
 * after a session of 10 minutes or more ended, at most one a day for each renter. Published in the reminder's own
 * transaction; durable.
 */
public record RatingWanted(UUID renterId, UUID sessionId) {}
