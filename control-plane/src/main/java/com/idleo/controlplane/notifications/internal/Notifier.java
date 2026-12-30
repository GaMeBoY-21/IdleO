package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.JobAges;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.Words;
import com.idleo.controlplane.identity.UserDirectory;
import com.idleo.controlplane.notifications.EmailNotSent;
import com.idleo.controlplane.notifications.EmailPriority;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells one person one thing (ADR 0026): checks their choices, keeps the message for their list, and emails it.
 * An event delivered again, as the durable event registry may after a failure, finds its message already made. The
 * email is claimed in its own transaction before it is sent, so two sends never run at once, and the claim goes back if
 * the mail server refuses it. A claim a killed process left behind expires ({@link NotificationStore#CLAIM}), and the
 * retry sends the email again under the same Message-ID and idempotency key: it may reach the mail server twice, and is
 * never lost. Each hand-over counts in
 * {@code notifications.emails} by {@code outcome} ({@code sent}, {@code failed}, or {@code suppressed} for an
 * address the provider said not to send to), which the email alert reads.
 */
@Component
class Notifier {

    private static final Logger log = LoggerFactory.getLogger(Notifier.class);

    private final NotificationPreferences preferences;
    private final NotificationStore store;
    private final UserDirectory users;
    private final EmailContent content;
    private final DailyEmails emails;
    private final TransactionTemplate own;
    private final MeterRegistry registry;
    private final EmailSuppressions suppressions;
    private final AccountProfiles profiles;
    private final Words words;
    private final OneAtATime oneAtATime;
    private final JobAges jobs;

    static final String HELD_JOB = "held-emails";
    static final int HELD_AT_ONCE = 100;

    Notifier(
            NotificationPreferences preferences,
            NotificationStore store,
            UserDirectory users,
            EmailContent content,
            DailyEmails emails,
            PlatformTransactionManager transactions,
            MeterRegistry registry,
            EmailSuppressions suppressions,
            AccountProfiles profiles,
            Words words,
            OneAtATime oneAtATime,
            JobAges jobs) {
        this.oneAtATime = oneAtATime;
        this.jobs = jobs;
        jobs.register(HELD_JOB);
        this.profiles = profiles;
        this.words = words;
        this.registry = registry;
        this.suppressions = suppressions;
        this.preferences = preferences;
        this.store = store;
        this.users = users;
        this.content = content;
        this.emails = emails;
        // Each step commits on its own, so it holds whatever the listener's transaction does afterwards.
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * @param dedupeKey names the event that caused this ("session-ended:" and the session id), so the same
     *     event never makes a second message
     * @throws EmailSender.EmailFailedException when the mail server refused the email; the caller lets it
     *     propagate and the event is retried
     */
    void tell(UUID userId, NotificationKind kind, String dedupeKey, Message english) {
        var reader = profiles.of(userId);
        var message = english.to(reader, words);
        var choice = preferences.read(userId).get(kind);
        // Locked kinds are on whatever was stored; the API never lets them be switched off (ADR 0024).
        boolean inApp = choice.inApp() || kind.locked();
        boolean emailWanted = kind.emailed() && (choice.email() || kind.locked());
        if (!inApp && !emailWanted) {
            return;
        }
        var stored = own.execute(status -> store.make(userId, kind, dedupeKey, message, inApp, emailWanted));
        if (stored == null || !stored.emailWanted() || stored.emailSentAt() != null || stored.heldUntil() != null) {
            return;
        }
        email(stored, kind, reader);
    }

    /** Sends a stored message's email, once: see the class's documentation. */
    private void email(NotificationStore.Stored stored, NotificationKind kind, AccountProfile reader) {
        var to = users.verifiedEmail(stored.userId());
        if (to.isEmpty()) {
            return;
        }
        if (suppressions.blocks(to.get(), kind)) {
            // It bounced, or the person reported our email as spam: kept in the app, never emailed (ADR 0036).
            registry.counter("notifications.emails", "outcome", "suppressed").increment();
            return;
        }
        if (!Boolean.TRUE.equals(own.execute(status -> store.claimEmail(stored.id())))) {
            if (store.emailOutstanding(stored.id())) {
                // Another send holds it, or one that died with its process: the event stays incomplete and is tried
                // again, or the email would be lost with the claim.
                throw new EmailSender.EmailFailedException(
                        "another send holds this email", new IllegalStateException("claimed, not sent"));
            }
            return;
        }
        try {
            // Money and safety are never held back for the day's limit.
            emails.send(
                    content.of(to.get(), kind, stored.message(), stored.id(), reader),
                    kind.locked() ? EmailPriority.ESSENTIAL : EmailPriority.ORDINARY);
        } catch (EmailNotSent held) {
            var until = Objects.requireNonNull(held.notBefore(), "only the day's limit holds an email here");
            own.executeWithoutResult(status -> store.holdEmail(stored.id(), until));
            registry.counter("notifications.emails", "outcome", "held").increment();
            return;
        } catch (RuntimeException refused) {
            own.executeWithoutResult(status -> store.releaseEmail(stored.id()));
            registry.counter("notifications.emails", "outcome", "failed").increment();
            throw refused;
        }
        own.executeWithoutResult(status -> store.markEmailSent(stored.id()));
        registry.counter("notifications.emails", "outcome", "sent").increment();
        log.info("Emailed message {} ({})", stored.id(), kind.slug());
    }

    /** The notices held for the day's limit whose day has come; one refused now waits for the next turn. */
    @Scheduled(fixedDelayString = "${notifications.email.held-every}")
    void sendHeld() {
        oneAtATime.run("notifications:held-emails", () -> {
            for (var stored : store.held(HELD_AT_ONCE)) {
                try {
                    NotificationKind.fromSlug(stored.kind())
                            .ifPresent(kind -> email(stored, kind, profiles.of(stored.userId())));
                } catch (RuntimeException refused) {
                    log.warn("A held notice couldn't be emailed; trying again later", refused);
                }
            }
            jobs.succeeded(HELD_JOB);
        });
    }

    /** In the app only, once for {@code dedupeKey}, whatever the kind would email: a broadcast without email (ADR 0056). */
    void tellInApp(UUID userId, NotificationKind kind, String dedupeKey, Message message) {
        own.execute(status -> store.make(userId, kind, dedupeKey, message.to(profiles.of(userId), words), true, false));
    }
}
