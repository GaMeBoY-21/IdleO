package com.idleo.controlplane.notifications.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Email from a development stack through a real provider (docs/runbooks/real-services.md): to one address only. How many
 * a day is {@link DailyEmails}'s, which never passes {@code notifications.email.free-tier.per-day}.
 */
@Component
@Primary
@ConditionalOnProperty("notifications.email.free-tier.per-day")
@EnableConfigurationProperties(EmailFreeTierProperties.class)
class FreeTierEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(FreeTierEmailSender.class);

    private final SmtpEmailSender smtp;
    private final EmailFreeTierProperties properties;

    FreeTierEmailSender(SmtpEmailSender smtp, EmailFreeTierProperties properties) {
        this.smtp = smtp;
        this.properties = properties;
    }

    @Override
    public void send(Email email) {
        if (!email.to().strip().equalsIgnoreCase(properties.onlyTo().strip())) {
            log.warn("Email {} not sent: the test sender delivers only to its owner's address", email.messageId());
            return;
        }
        smtp.send(email);
    }
}
