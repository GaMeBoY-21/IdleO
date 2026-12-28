package com.idleo.controlplane.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * A person made an API key in Account (ADR 0088). One the command line got is told as {@link NewDeviceSignedIn}.
 *
 * @param name what they called it
 */
public record ApiKeyMade(UUID userId, UUID keyId, String name, Instant at) {}
