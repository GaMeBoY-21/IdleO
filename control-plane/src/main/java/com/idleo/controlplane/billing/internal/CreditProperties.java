package com.idleo.controlplane.billing.internal;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Limits on free credit grants (ADR 0014), which bound the damage of a typo; and on what an admin gives without another's
 * approval (ADR 0083), which the prod profile refuses above ₹1,000 and ₹5,000 (ProductionSettingsGuard).
 *
 * @param maxGrantPaise the most one grant may give
 * @param maxWalletPaise a grant is refused if it would take the wallet's balance above this
 * @param atOncePaise the most one grant, or one invite's credit, may give without another admin's approval
 * @param atOnceDayPaise the most one admin may give that way in any 24 hours
 */
@ConfigurationProperties("billing.credits")
@Validated
record CreditProperties(
        @Positive long maxGrantPaise,
        @Positive long maxWalletPaise,
        @Positive long atOncePaise,
        @Positive long atOnceDayPaise) {}
