package com.idleo.controlplane.agentgateway;

import java.time.Instant;
import java.util.UUID;

/** Implemented by the sessions module: how many jobs a laptop lost, for its history (ADR 0107). */
public interface SessionLosses {

    /** Attempts on this host lost from {@code from} up to {@code to}. */
    int lost(UUID hostId, Instant from, Instant to);
}
