package com.idleo.controlplane.messaging;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A message was sent (ADR 0078): recorded with it, in the same transaction, and delivered after it commits. Durable.
 *
 * @param sessionId the session it's about, when the sender picked one
 */
public record MessageSent(
        UUID messageId,
        UUID threadId,
        UUID senderId,
        UUID recipientId,
        @Nullable UUID sessionId,
        Instant at) {}
