package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.Words;
import com.idleo.controlplane.identity.SignInCodeEmails;
import com.idleo.controlplane.notifications.EmailPriority;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The email with a sign-in code (ADR 0084), sent while the person waits, never queued with the notices and never stored: the
 * code is in its subject, so it can be read from the inbox's list, and in its body.
 */
@Component
class SignInCodeEmailSender implements SignInCodeEmails {

    private final EmailContent content;
    private final DailyEmails emails;
    private final Words words;

    SignInCodeEmailSender(EmailContent content, DailyEmails emails, Words words) {
        this.content = content;
        this.emails = emails;
        this.words = words;
    }

    @Override
    public void send(String to, String code, UUID messageId, long minutes) {
        // Nobody has said who they are yet, so it's written for a reader we don't know, as every signed-out email is.
        var reader = AccountProfile.INDIA;
        var message = new Message(
                        code + " is your IdleO code",
                        "Type this code where you're signing in to IdleO. It works once, for " + minutes
                                + " minutes.\n\n"
                                + "Never share it: nobody from IdleO will ever ask you for it. If you didn't ask for it,"
                                + " ignore this email; nobody can sign in without the code.",
                        "/sign-in/")
                .to(reader, words);
        emails.send(content.code(to, code, message, messageId, reader), EmailPriority.ESSENTIAL);
    }
}
