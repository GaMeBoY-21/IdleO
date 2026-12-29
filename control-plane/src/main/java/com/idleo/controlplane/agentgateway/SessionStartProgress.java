package com.idleo.controlplane.agentgateway;

import java.util.UUID;

/**
 * A port the agent gateway declares and the sessions module implements: while an attempt gets ready, the agent's
 * heartbeats say how far its downloads have got, the renter's own image (ADR 0042) and then the job's files (ADR 0097).
 * Heartbeats aren't acked, so a failure here is logged and the next heartbeat carries it again.
 */
public interface SessionStartProgress {

    void onImagePull(UUID hostId, UUID sessionId, int attempt, long doneBytes, long totalBytes);

    /** The inputs and the checkpoint to carry on from: bytes downloaded so far, 0 as it begins. */
    void onStaged(UUID hostId, UUID sessionId, int attempt, long stagedBytes);
}
