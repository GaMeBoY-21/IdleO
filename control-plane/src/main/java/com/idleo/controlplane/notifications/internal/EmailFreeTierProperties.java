package com.idleo.controlplane.notifications.internal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * What a development stack may send through a real provider (docs/runbooks/real-services.md). Set only in the {@code real}
 * profile; the prod profile refuses it, and any other refuses Resend without it (ProductionSettingsGuard).
 *
 * @param perDay the most emails a day, UTC's, as the provider counts them
 * @param onlyTo the one address email is sent to: all a provider's test sender delivers to
 */
@ConfigurationProperties("notifications.email.free-tier")
@Validated
record EmailFreeTierProperties(
        @Positive int perDay, @NotBlank String onlyTo) {}
