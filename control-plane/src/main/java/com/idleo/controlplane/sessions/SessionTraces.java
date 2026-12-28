package com.idleo.controlplane.sessions;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What storage received from an attempt, and when, by storage's own clock (ADR 0093): the trace a job leaves that neither the
 * laptop's app nor we wrote down. For the trust module, as evidence that a job ran; never for a charge.
 */
public interface SessionTraces {

    /** One kind of file: how many, how large together, and when the first and the last arrived. */
    record Received(
            int files,
            long bytes,
            @Nullable Instant first,
            @Nullable Instant last) {}

    record Trace(Received logs, Received checkpoints, Received outputs) {}

    /** What's in storage of this attempt now. Lists storage, so never inside a database transaction. */
    Trace of(UUID sessionId, int attempt);

    /** A file as storage has it, and when it arrived. */
    record StoredOutput(byte[] content, Instant arrivedAt) {}

    /** One output of the attempt by its path; empty when there's none, or it's larger than {@code maxBytes}. */
    Optional<StoredOutput> output(UUID sessionId, int attempt, String path, int maxBytes);
}
