package com.idleo.controlplane.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * An account was signed in to from a kind of device it hasn't been before, or a command line was given a key (ADR 0026).
 * Published in the sign-in's own transaction.
 *
 * @param signInId names this sign-in, so it's told once
 * @param device what it was, such as "Chrome on Windows" or "the command line on my-laptop"
 */
public record NewDeviceSignedIn(UUID userId, UUID signInId, String device, Instant at) {}
