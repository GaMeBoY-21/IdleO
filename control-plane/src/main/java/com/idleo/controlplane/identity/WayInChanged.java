package com.idleo.controlplane.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * A way into an account was added, removed or changed (ADR 0068): Google, the email, the phone number or the
 * password (ADR 0084). Published in
 * the identity module's own transaction, so the person is told once, on every device they read us on.
 *
 * @param changeId names this change, so it's told once
 * @param way {@code google}, {@code email}, {@code phone} or {@code password}
 * @param change {@code added}, {@code removed} or {@code changed}
 */
public record WayInChanged(UUID userId, UUID changeId, String way, String change, Instant at) {}
