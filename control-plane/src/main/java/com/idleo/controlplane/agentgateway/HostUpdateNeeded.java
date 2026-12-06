package com.idleo.controlplane.agentgateway;

import java.util.UUID;

/**
 * A host connected with an agent older than the oldest release we support, and no update is on its way to it (it rolled
 * the release back, or it isn't in the rollout), so it takes no work until its owner installs the app again (ADR 0026).
 *
 * @param minimumVersion the oldest supported release, so an owner is told once for each
 */
public record HostUpdateNeeded(UUID hostId, String minimumVersion) {}
