package com.idleo.controlplane.hosts;

import java.util.Optional;
import java.util.UUID;

/**
 * Whether a new laptop is given a job with a known answer before it opens to renters (ADR 0093), and which account books it.
 * The hosts module declares this port and the trust module, whose the jobs are, implements it.
 */
public interface HostTests {

    /** The account our test jobs are booked by; empty while they're off, and then an approved laptop opens at once. */
    Optional<UUID> account();
}
