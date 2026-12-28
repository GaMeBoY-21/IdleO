package com.idleo.controlplane.hosts;

import java.time.Instant;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * Whether a laptop is open to renters, for the trust module, whose test jobs decide it (ADR 0093). A laptop an admin approved
 * while test jobs are on is <b>checking</b>: only the account that books them may use it, until one has given the right answer.
 * One that gave a wrong answer, or a far too slow one, is <b>stopped</b>: no new job, until an admin decides. What runs on it
 * finishes.
 */
public interface HostChecks {

    /** The laptops waiting for their first test job, and since when. */
    Map<UUID, Instant> checking();

    /** Its test job passed: a new laptop opens to renters. Nothing for one that is open or stopped. */
    void passed(UUID hostId);

    /** No new job on this laptop. Runs in the caller's transaction. */
    void stop(UUID hostId);

    /** An admin let a stopped laptop go on: it's open again. Runs in the caller's transaction. */
    void allow(UUID hostId, String reason);

    /** The most a GPU model can calculate, in billions of 32-bit calculations a second; empty for one we have no figure for. */
    OptionalInt mostGflops(String gpuModel);
}
