package com.idleo.controlplane.agentgateway;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A host takes no new jobs because of its app's version (ADR 0094): it connected with one that must update or is blocked
 * and no update is on its way, or its version was blocked.
 *
 * @param version the version it runs, so an owner is told once for each
 * @param state must_update or blocked
 * @param message why, in plain words
 */
public record HostUpdateNeeded(
        UUID hostId,
        @Nullable String version,
        @Nullable String state,
        @Nullable String message) {}
