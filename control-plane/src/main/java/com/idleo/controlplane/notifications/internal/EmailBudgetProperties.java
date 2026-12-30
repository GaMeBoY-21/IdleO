package com.idleo.controlplane.notifications.internal;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code notifications.email.daily} (ADR 0105): the day's emails, by the provider's plan (Resend's free one: 100 a
 * day). Ordinary email stops at {@code ordinary-up-to} and what can wait stops sooner, so what's left is kept for money,
 * safety and account emails, which are never held back.
 */
@ConfigurationProperties("notifications.email.daily")
@Validated
record EmailBudgetProperties(
        @DefaultValue("100") @Min(1) int limit,
        @DefaultValue("70") @Min(0) int ordinaryUpTo,
        @DefaultValue("50") @Min(0) int canWaitUpTo) {

    EmailBudgetProperties {
        if (canWaitUpTo > ordinaryUpTo || ordinaryUpTo > limit) {
            throw new IllegalArgumentException(
                    "notifications.email.daily: can-wait-up-to <= ordinary-up-to <= limit, so the important ones keep a share");
        }
    }
}
