package com.idleo.controlplane.notifications;

/**
 * The email provider says an email bounced for good (ADR 0036, ADR 0105): told at once, in the provider's own call, so
 * a module that keeps what it sent can mark it. No address: only what names the email.
 *
 * @param messageId the email's {@code Message-ID} as the provider gives it, empty when it gives none
 * @param subject its subject line
 */
public record EmailBounced(String messageId, String subject) {}
