package com.idleo.controlplane.identity.internal;

import java.util.Set;
import java.util.UUID;

/**
 * A recycled-number check asks the provider to lock the account down (ADR 0068, {@link NumberChecks}), published in the
 * check's own transaction and carried out after it by {@link ProviderLockdowns}, again until the provider answers.
 *
 * @param keep the provider's ids of the ways in to leave: {@code google.com}, {@code password}, {@code phone}
 * @param endSessions whether every session the account has at the provider ends
 */
public record ProviderLockdown(UUID userId, Set<String> keep, boolean endSessions) {}
