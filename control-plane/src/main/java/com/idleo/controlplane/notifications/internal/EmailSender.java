package com.idleo.controlplane.notifications.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The one way an email leaves the control plane (ADR 0026). Today one implementation speaks SMTP, to a local mail
 * catcher in development and to the production provider later; nothing else knows which, so choosing a provider
 * changes configuration, not code (docs/runbooks/email.md).
 */
interface EmailSender {

    /**
     * A plain-text email with a simple HTML twin; no images, no tracking.
     *
     * @param messageId the {@code Message-ID}, the same for every try at one notification, so a resend after a retry
     *     is the same email to the person's mail server
     * @param unsubscribe where a mail client's unsubscribe button goes ({@code List-Unsubscribe}): the person's email
     *     choices, for the kinds they can switch off; null for money and safety, which are always sent
     */
    record Email(
            String to,
            String subject,
            String text,
            String html,
            String messageId,
            @Nullable String unsubscribe,
            @Nullable String from,
            @Nullable String replyTo,
            Map<String, String> headers) {

        /**
         * A line break in anything that becomes a header would add headers of its writer's choosing: refused, but in
         * the subject, which is free words, where it's only a space.
         */
        public Email {
            subject = subject.replaceAll("[\\r\\n]+", " ");
            headers = Map.copyOf(headers);
            var all = new ArrayList<String>(Arrays.asList(to, messageId, unsubscribe, from, replyTo));
            headers.forEach((name, value) -> all.addAll(Arrays.asList(name, value)));
            if (all.stream()
                    .anyMatch(value -> value != null && (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0))) {
                throw new IllegalArgumentException("a line break in an email header");
            }
        }

        /** From our usual address, answered at the one that takes no replies, with no headers of its own. */
        Email(String to, String subject, String text, String html, String messageId, @Nullable String unsubscribe) {
            this(to, subject, text, html, messageId, unsubscribe, null, null, Map.of());
        }
    }

    /** The mail server didn't take it. The caller may try again. */
    class EmailFailedException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        EmailFailedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    void send(Email email);
}
