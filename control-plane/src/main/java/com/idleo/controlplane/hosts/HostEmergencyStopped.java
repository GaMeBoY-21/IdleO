package com.idleo.controlplane.hosts;

import java.util.UUID;

/** The owner used the emergency stop (ADR 0107): whatever this host runs ends now. */
public record HostEmergencyStopped(UUID hostId) {}
