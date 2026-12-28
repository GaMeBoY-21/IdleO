package com.idleo.controlplane.sessions;

import java.time.Duration;
import java.util.UUID;

/**
 * Our own jobs, booked by a platform account the way a renter books theirs (ADR 0093): the same checks, the same price, the same
 * hold on its credit, the same offer to the laptop. Everything a renter's booking can be refused for refuses one of these too, as
 * the same {@code ApiProblem}.
 */
public interface PlatformJobs {

    /**
     * A Python program for "Run your code", on one laptop.
     *
     * @param key names this job: booking it again returns the session it made
     * @param folder what its folder is called
     * @param program its {@code main.py}
     * @param gpu the laptop, by its name in the list of GPUs
     * @param pricePerHour its price now, in minor units of the account's currency
     * @param maxSpend the most it may cost, in the same
     */
    record Job(
            UUID key, String folder, String program, UUID gpu, long pricePerHour, Duration maxRuntime, long maxSpend) {}

    /** Whether "Run your code" can be booked: its image is published. */
    boolean offered();

    /** Books it; the session. */
    UUID book(UUID account, Job job);

    /** Whether a renter's session waits for a GPU now, this account's own apart. */
    boolean rentersWait(UUID account);

    /** Stops one of this account's jobs, or cancels it if it hasn't started; nothing once it's over. */
    void stop(UUID account, UUID sessionId);
}
