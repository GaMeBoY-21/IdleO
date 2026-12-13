package com.idleo.controlplane.billing;

import java.net.URI;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Stripe (ADR 0066), for the markets whose payments or payouts go through it: from the environment, never in code or
 * settings files. With no secret key Stripe is off, and no country that needs it can open. Test mode only for now: {@code
 * ProductionSettingsGuard} refuses a live key everywhere.
 *
 * @param apiUrl Stripe's API; the tests point it at the fake (a development setting the prod profile refuses)
 * @param secretKey {@code STRIPE_SECRET_KEY}: {@code sk_test_…}, or a restricted {@code rk_test_…}
 * @param webhookSecret {@code STRIPE_WEBHOOK_SECRET}: checks the payments endpoint's {@code Stripe-Signature}
 * @param connectWebhookSecret {@code STRIPE_CONNECT_WEBHOOK_SECRET}: the same for hosts' connected accounts
 * @param taxCode Stripe Tax's code for what credit buys; blank for the account's default
 * @param timeout how long one call to Stripe may take
 */
@ConfigurationProperties("stripe")
public record StripeProperties(
        URI apiUrl,
        @Nullable String secretKey,
        @Nullable String webhookSecret,
        @Nullable String connectWebhookSecret,
        @Nullable String taxCode,
        Duration timeout) {

    /** Whether Stripe can be called: a key is set. */
    public boolean enabled() {
        return secretKey != null && !secretKey.isBlank();
    }
}
