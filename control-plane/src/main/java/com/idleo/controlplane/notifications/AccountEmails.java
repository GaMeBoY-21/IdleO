package com.idleo.controlplane.notifications;

import com.idleo.controlplane.AccountProfile;
import java.util.UUID;

/**
 * What the privacy module tells a person about their account and their data (ADR 0037): always sent, whatever their
 * choices, because it's about their account. The notifications module implements it; nothing it sends names anyone
 * but the person.
 */
public interface AccountEmails {

    /**
     * Tells the person in the app and by email, once for {@code dedupeKey}: their export is ready, their account will
     * be deleted on a date, or the day before.
     *
     * @param link a path in the web app, such as {@code /account/data/}
     * @throws RuntimeException when the mail server refused it; the caller tries again later
     */
    void tell(UUID userId, String dedupeKey, String title, String body, String link);

    /**
     * One email to {@code to}, kept nowhere: a link that is itself a secret, or the last word to an account that's
     * gone. It's about an account, so it's never held back for the day's limit. {@code messageId} names it however often it's tried.
     *
     * @throws RuntimeException when the mail server refused it; the caller tries again later
     */
    void sendOnce(String to, AccountProfile reader, UUID messageId, String title, String body, String link);

    /** The same, leading to a path on the host site (ADR 0058). */
    void sendOnceToHost(String to, AccountProfile reader, UUID messageId, String title, String body, String link);

    /**
     * News nobody is waiting on, such as a country opening: like the two above, but it waits for a day with room (ADR
     * 0105) rather than take the share kept for sign-in codes and money, so it may throw {@link EmailNotSent}.
     */
    void sendNews(
            String to, AccountProfile reader, UUID messageId, String title, String body, String link, boolean hostSite);

    /**
     * One support email (ADR 0105), at most as many a day as its priority's share allows.
     *
     * @throws EmailNotSent when it didn't go, saying why
     */
    void send(Letter letter);
}
