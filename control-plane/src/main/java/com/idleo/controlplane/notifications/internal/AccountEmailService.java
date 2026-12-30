package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.Words;
import com.idleo.controlplane.notifications.AccountEmails;
import com.idleo.controlplane.notifications.EmailNotSent;
import com.idleo.controlplane.notifications.EmailPriority;
import com.idleo.controlplane.notifications.Letter;
import java.util.HashMap;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class AccountEmailService implements AccountEmails {

    private final Notifier notifier;
    private final EmailContent content;
    private final DailyEmails emails;
    private final Words words;
    private final EmailSuppressions suppressions;
    private final NotificationProperties properties;

    AccountEmailService(
            Notifier notifier,
            EmailContent content,
            DailyEmails emails,
            Words words,
            EmailSuppressions suppressions,
            NotificationProperties properties) {
        this.words = words;
        this.notifier = notifier;
        this.content = content;
        this.emails = emails;
        this.suppressions = suppressions;
        this.properties = properties;
    }

    @Override
    public void tell(UUID userId, String dedupeKey, String title, String body, String link) {
        notifier.tell(userId, NotificationKind.ACCOUNT_AND_DATA, dedupeKey, new Message(title, body, link));
    }

    @Override
    public void sendOnce(String to, AccountProfile reader, UUID messageId, String title, String body, String link) {
        emails.send(
                content.direct(to, new Message(title, body, link).to(reader, words), messageId, reader),
                EmailPriority.ESSENTIAL);
    }

    @Override
    public void sendOnceToHost(
            String to, AccountProfile reader, UUID messageId, String title, String body, String link) {
        var message = new Message(title, body, link).onHostSite();
        emails.send(content.direct(to, message.to(reader, words), messageId, reader), EmailPriority.ESSENTIAL);
    }

    @Override
    public void sendNews(
            String to,
            AccountProfile reader,
            UUID messageId,
            String title,
            String body,
            String link,
            boolean hostSite) {
        var message = new Message(title, body, link);
        emails.send(
                content.direct(to, (hostSite ? message.onHostSite() : message).to(reader, words), messageId, reader),
                EmailPriority.ORDINARY);
    }

    @Override
    public void send(Letter letter) {
        if (!letter.evenIfBounced() && suppressions.blocks(letter.to(), NotificationKind.ACCOUNT_AND_DATA)) {
            throw new EmailNotSent(EmailNotSent.Why.BOUNCED, null, null);
        }
        var message = new Message(letter.title(), letter.body(), letter.link()).to(letter.reader(), words);
        var plain = content.direct(letter.to(), message, letter.id(), letter.reader());
        var headers = new HashMap<String, String>();
        if (letter.automatic()) {
            // RFC 3834: no auto-responder answers it, so two machines never write to each other forever.
            headers.put("Auto-Submitted", "auto-generated");
        }
        if (letter.answering() != null) {
            headers.put("In-Reply-To", letter.answering());
            headers.put("References", letter.answering());
        }
        try {
            emails.send(
                    new EmailSender.Email(
                            plain.to(),
                            plain.subject(),
                            plain.text(),
                            plain.html(),
                            plain.messageId(),
                            null,
                            "IdleO Support <support@" + properties.senderDomain() + ">",
                            letter.replyTo(),
                            headers),
                    letter.priority());
        } catch (EmailSender.EmailFailedException refused) {
            throw new EmailNotSent(EmailNotSent.Why.REFUSED, null, refused);
        }
    }
}
