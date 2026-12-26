package com.idleo.controlplane.identity.internal;

import java.util.UUID;

/**
 * The person took their password off (ADR 0084): published in that transaction, and carried out at the provider after it by
 * {@link ProviderLockdowns}, again until the provider answers.
 */
public record PasswordRemoved(UUID userId) {}
