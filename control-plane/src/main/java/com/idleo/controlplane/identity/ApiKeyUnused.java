package com.idleo.controlplane.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * An API key nobody has used for {@code identity.api-keys.unused-after} (ADR 0088): told once, until it's used again.
 *
 * @param since when it was last used, or made if it never was
 */
public record ApiKeyUnused(UUID userId, UUID keyId, String name, Instant since) {}
