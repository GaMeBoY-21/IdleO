package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.OutsideService;
import com.idleo.controlplane.OutsideServices;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * Sends email over SMTP with Spring's mail sender, which the {@code spring.mail.*} settings configure: Mailpit
 * locally, the production provider's relay later. Chosen by {@code notifications.email.provider=smtp}, the default;
 * tests set it to {@code recording} and read what would have been sent.
 */
@Component
@ConditionalOnProperty(name = "notifications.email.provider", havingValue = "smtp", matchIfMissing = true)
class SmtpEmailSender implements EmailSender {

    /** As many as the notices' listeners, with room for an email someone waits for. */
    private static final int AT_ONCE = 5;

    private final JavaMailSenderImpl mail;
    private final OutsideService service;
    private final NotificationProperties properties;

    SmtpEmailSender(JavaMailSenderImpl mail, NotificationProperties properties, OutsideServices outside) {
        this.service = outside.service("mail", AT_ONCE);
        this.mail = mail;
        this.properties = properties;
    }

    @Override
    public void send(Email email) {
        try {
            var message = message(email);
            service.call(
                    () -> {
                        mail.send(message);
                        return true;
                    },
                    sent -> false);
        } catch (MessagingException | MailException | IOException e) {
            throw new EmailFailedException("The mail server didn't take the email", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EmailFailedException("interrupted while sending the email", e);
        }
    }

    /**
     * The message as it goes out: plain text with its HTML twin, the notification's own {@code Message-ID} (JavaMail
     * would make a new one on every try), and, for the kinds a person can switch off, {@code List-Unsubscribe} to their
     * email choices (RFC 2369), which mail clients show as an unsubscribe button.
     */
    MimeMessage message(Email email) throws MessagingException {
        var message = new MimeMessage(mail.getSession()) {
            @Override
            protected void updateMessageID() throws MessagingException {
                setHeader("Message-ID", email.messageId());
            }
        };
        var helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
        helper.setFrom(email.from() == null ? properties.email().from() : email.from());
        // Nobody reads replies but support's own (ADR 0105): every other email says to answer in the app (ADR 0037).
        helper.setReplyTo(email.replyTo() == null ? "no-reply@" + properties.senderDomain() : email.replyTo());
        helper.setTo(email.to());
        // The same however often it's tried, so Resend sends one email of it (its keys are kept 24 hours); any other
        // server ignores the header.
        message.setHeader("Resend-Idempotency-Key", email.messageId().replaceAll("[<>]", ""));
        helper.setSubject(email.subject());
        helper.setText(email.text(), email.html());
        if (email.unsubscribe() != null) {
            message.setHeader("List-Unsubscribe", "<" + email.unsubscribe() + ">");
        }
        for (var header : email.headers().entrySet()) {
            message.setHeader(header.getKey(), header.getValue());
        }
        message.saveChanges();
        return message;
    }
}
