package com.idleo.controlplane.identity;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An account's username changed (ADR 0077): the person renamed, Trust & Safety reset it ({@code to} null until they
 * choose again), or they chose one after a reset ({@code from} null). Not sent for an account's first username. Published
 * in the transaction that changed it, so the people they talk to can be told once.
 */
public record UsernameChanged(
        UUID account, @Nullable String from, @Nullable String to, Instant at) {}
