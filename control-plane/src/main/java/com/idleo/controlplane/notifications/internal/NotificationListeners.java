package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.agentgateway.HostUpdateNeeded;
import com.idleo.controlplane.billing.EarningsClawedBack;
import com.idleo.controlplane.billing.FreeCreditAdded;
import com.idleo.controlplane.billing.TopUpConfirmed;
import com.idleo.controlplane.billing.WeekEarned;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.identity.AdminNoticed;
import com.idleo.controlplane.identity.ApiKeyMade;
import com.idleo.controlplane.identity.ApiKeyUnused;
import com.idleo.controlplane.identity.NewDeviceSignedIn;
import com.idleo.controlplane.identity.WayInChanged;
import com.idleo.controlplane.images.ImageBlocked;
import com.idleo.controlplane.messaging.MessagesWaiting;
import com.idleo.controlplane.notifications.Announcement;
import com.idleo.controlplane.payouts.PayoutMethodChanged;
import com.idleo.controlplane.payouts.PayoutSettled;
import com.idleo.controlplane.scheduling.GpuFree;
import com.idleo.controlplane.sessions.AttemptLost;
import com.idleo.controlplane.sessions.OutputsExpiring;
import com.idleo.controlplane.sessions.SessionCosts;
import com.idleo.controlplane.sessions.SessionLowOnCredit;
import com.idleo.controlplane.sessions.SessionNeverRan;
import com.idleo.controlplane.sessions.SessionOutcomes;
import com.idleo.controlplane.sessions.SessionOutcomes.Outcome;
import com.idleo.controlplane.sessions.SessionSettled;
import com.idleo.controlplane.trust.RatingWanted;
import com.idleo.controlplane.trust.ReportResolved;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns what other modules announce into messages (ADR 0026). Each listener is durable and retried by Spring
 * Modulith's event registry, so each is safe to run twice: the message's dedupe key is the event it answers.
 * Nothing here reaches into another module; it asks their public ports.
 */
@Component
class NotificationListeners {

    private static final Logger log = LoggerFactory.getLogger(NotificationListeners.class);
    private static final Set<String> CREDIT_STOPS = Set.of("credit_exhausted", "max_spend_reached");
    private static final String RENTER_STOPPED = "renter_stopped";
    private static final String OPERATOR_STOPPED = "operator_stopped";
    private static final String STOPPED_WHEN_LOST = "host_lost_stopped";

    private final SessionOutcomes sessions;
    private final SessionCosts costs;
    private final HostOwners owners;
    private final Messages messages;
    private final Notifier notifier;

    private final AccountProfiles profiles;

    NotificationListeners(
            SessionOutcomes sessions,
            SessionCosts costs,
            HostOwners owners,
            Messages messages,
            Notifier notifier,
            AccountProfiles profiles) {
        this.profiles = profiles;
        this.sessions = sessions;
        this.costs = costs;
        this.owners = owners;
        this.messages = messages;
        this.notifier = notifier;
    }

    /** Something an admin must be told about their access or an approval (ADR 0051): in the app and by email. */
    @NoticeListener
    void on(AdminNoticed event) {
        notifier.tell(
                event.userId(),
                NotificationKind.ACCOUNT_AND_DATA,
                event.dedupeKey(),
                new Message(event.title(), event.body(), event.link()));
    }

    /** One person's copy of a notice sent to many (ADR 0056): in the app, and by email when it says so. */
    @NoticeListener
    void on(Announcement event) {
        var message = new Message(event.title(), event.body(), event.link());
        if (event.email()) {
            notifier.tell(event.userId(), NotificationKind.ACCOUNT_AND_DATA, event.dedupeKey(), message);
        } else {
            notifier.tellInApp(event.userId(), NotificationKind.ACCOUNT_AND_DATA, event.dedupeKey(), message);
        }
    }

    /** A GPU like the one a renter waits for is free (ADR 0087). */
    @NoticeListener
    void on(GpuFree event) {
        notifier.tell(
                event.userId(),
                NotificationKind.GPU_FREE,
                "gpu-free:" + event.userId() + ":" + event.askedAt(),
                messages.gpuFree(event));
    }

    /** Messages unread for a while: at most once an hour for each thread, by the messaging module's own count. */
    @NoticeListener
    void on(MessagesWaiting event) {
        notifier.tell(
                event.recipientId(),
                NotificationKind.MESSAGES,
                "messages:" + event.threadId() + ":" + event.firstUnread(),
                messages.messagesWaiting(event.threadId(), event.from(), event.unread(), event.toHost()));
    }

    /** A session that ran has ended and its last charge is posted: how it went, with what it cost. */
    @NoticeListener
    void on(SessionSettled event) {
        var session = outcome(event.sessionId());
        if (session == null) {
            return;
        }
        var charged = money(session.renterId(), costs.of(event.sessionId()).chargedPaise());
        var key = "session-ended:" + event.sessionId();
        switch (session.state()) {
            case "COMPLETED" -> {
                if (RENTER_STOPPED.equals(session.stoppedFor())) {
                    return; // They did it themselves.
                }
                var stoppedFor = session.stoppedFor();
                if (OPERATOR_STOPPED.equals(stoppedFor)) {
                    notifier.tell(
                            session.renterId(),
                            NotificationKind.SESSION_FAILED,
                            key,
                            messages.stoppedByUs(session, charged));
                } else if (stoppedFor != null && CREDIT_STOPS.contains(stoppedFor)) {
                    notifier.tell(
                            session.renterId(),
                            NotificationKind.STOPPED_FOR_CREDIT,
                            key,
                            messages.stopped(session, stoppedFor, charged));
                } else {
                    notifier.tell(
                            session.renterId(),
                            NotificationKind.SESSION_COMPLETED,
                            key,
                            messages.completed(session, charged));
                }
            }
            case "FAILED", "ENDED_REFUNDED" ->
                notifier.tell(
                        session.renterId(), NotificationKind.SESSION_FAILED, key, messages.failed(session, charged));
            default -> log.warn("Session {} settled in state {}; nothing to tell", event.sessionId(), session.state());
        }
    }

    /** A session that never ran: no GPU was free, or it failed before it started. Nothing was charged. */
    @NoticeListener
    void on(SessionNeverRan event) {
        var session = outcome(event.sessionId());
        if (session == null) {
            return;
        }
        var key = "session-ended:" + event.sessionId();
        if ("NO_HOST_FREE".equals(session.state())) {
            notifier.tell(session.renterId(), NotificationKind.NO_HOST_FREE, key, messages.noHostFree(session));
        } else if ("FAILED".equals(session.state())) {
            notifier.tell(
                    session.renterId(),
                    NotificationKind.SESSION_FAILED,
                    key,
                    messages.failed(session, money(session.renterId(), 0)));
        }
    }

    /** A renter's own image was blocked after its check: each owner once, for each of their images of it (ADR 0042). */
    @NoticeListener
    void on(ImageBlocked event) {
        for (var image : event.images()) {
            notifier.tell(
                    image.ownerId(),
                    NotificationKind.IMAGE_BLOCKED,
                    "image-blocked:" + image.imageId(),
                    messages.imageBlocked(image.reference(), event.reason()));
        }
    }

    /** A finished session still waits for its rating: the one reminder, once a session (ADR 0028's addendum). */
    @NoticeListener
    void on(RatingWanted event) {
        var session = outcome(event.sessionId());
        if (session == null) {
            return;
        }
        notifier.tell(
                event.renterId(),
                NotificationKind.RATING_REMINDER,
                "rating-reminder:" + event.sessionId(),
                messages.ratingWanted(session));
    }

    /** The renter's report on a session was answered: once a report. */
    @NoticeListener
    void on(ReportResolved event) {
        var session = outcome(event.sessionId());
        if (session == null) {
            return;
        }
        notifier.tell(
                event.renterId(),
                NotificationKind.REPORT_ANSWERED,
                "report-answered:" + event.disputeId(),
                messages.reportAnswered(
                        session,
                        event.refundPaise() == null ? null : money(session.renterId(), event.refundPaise()),
                        event.reason()));
    }

    /** A payout left for the host, or came back: once a payout (ADR 0040). */
    @NoticeListener
    void on(PayoutSettled event) {
        var message = event.outcome().equals("processed")
                ? messages.payoutProcessed(
                        money(event.userId(), event.netPaise()),
                        money(event.userId(), event.tdsPaise()),
                        profiles.of(event.userId()).inIndia())
                : messages.payoutReturned(
                        money(event.userId(), event.netPaise()),
                        event.outcome().equals("reversed"),
                        java.util.Objects.requireNonNullElse(event.why(), "It's back in your earnings."));
        notifier.tell(
                event.userId(), NotificationKind.PAYOUT, "payout-" + event.outcome() + ":" + event.payoutId(), message);
    }

    /** The UPI ID payouts go to changed: told at once, by email too, so a change they didn't make is caught. */
    @NoticeListener
    void on(PayoutMethodChanged event) {
        notifier.tell(
                event.userId(),
                NotificationKind.PAYOUT,
                "payout-method-changed:" + event.methodId(),
                messages.payoutMethodChanged(event.holdUntil()));
    }

    /** Earnings already paid out were refunded to a renter: the owner is told what was taken and what's owed. */
    @NoticeListener
    void on(EarningsClawedBack event) {
        notifier.tell(
                event.ownerId(),
                NotificationKind.PAYOUT,
                "clawback:" + event.clawbackId(),
                messages.clawedBack(
                        money(event.ownerId(), event.amountPaise()),
                        money(event.ownerId(), event.owedPaise()),
                        event.sessionId(),
                        event.at()));
    }

    /** A top-up's credit is in: once a top-up. */
    @NoticeListener
    void on(TopUpConfirmed event) {
        notifier.tell(
                event.userId(),
                NotificationKind.TOP_UP_CONFIRMED,
                "top-up-confirmed:" + event.topUpId(),
                messages.topUpConfirmed(money(event.userId(), event.amountPaise())));
    }

    /** Free credit an admin or an invite added: once a grant, in the bell only. */
    @NoticeListener
    void on(FreeCreditAdded event) {
        notifier.tellInApp(
                event.userId(),
                NotificationKind.ACCOUNT_AND_DATA,
                "free-credit-added:" + event.grantId(),
                messages.freeCreditAdded(money(event.userId(), event.minorUnits())));
    }

    /** What an owner's machines earned last week: once a week. */
    @NoticeListener
    void on(WeekEarned event) {
        notifier.tell(
                event.ownerId(),
                NotificationKind.WEEKLY_EARNINGS,
                "weekly-earnings:" + event.ownerId() + ":" + event.weekStart(),
                messages.weeklyEarnings(event.weekStart(), money(event.ownerId(), event.netPaise()), event.machines()));
    }

    /** A sign-in from a device the account hasn't used before, or a command line given a key: once each. */
    @NoticeListener
    void on(NewDeviceSignedIn event) {
        notifier.tell(
                event.userId(),
                NotificationKind.NEW_DEVICE_SIGN_IN,
                "new-device:" + event.signInId(),
                messages.newDevice(event.device(), event.at()));
    }

    /** An API key made in Account (ADR 0088): once. */
    @NoticeListener
    void on(ApiKeyMade event) {
        notifier.tell(
                event.userId(),
                NotificationKind.API_KEYS,
                "api-key-made:" + event.keyId(),
                messages.apiKeyMade(event.name(), event.at()));
    }

    /** An API key nobody has used for months (ADR 0088): once for each time it was last used. */
    @NoticeListener
    void on(ApiKeyUnused event) {
        notifier.tell(
                event.userId(),
                NotificationKind.API_KEYS,
                "api-key-unused:" + event.keyId() + ":" + event.since(),
                messages.apiKeyUnused(event.name(), event.since()));
    }

    /** A way into the account added, removed or changed (ADR 0068): once each, to the verified email and in the app. */
    @NoticeListener
    void on(WayInChanged event) {
        notifier.tell(
                event.userId(),
                NotificationKind.WAYS_IN_CHANGED,
                "ways-in:" + event.changeId(),
                messages.waysInChanged(event.way(), event.change(), event.at()));
    }

    /** Outputs about to be deleted: once for the sessions found together. */
    @NoticeListener
    void on(OutputsExpiring event) {
        var session = event.sessions() == 1 ? outcome(event.sessionId()) : null;
        notifier.tell(
                event.renterId(),
                NotificationKind.OUTPUTS_EXPIRING,
                "outputs-expiring:" + event.sessionId(),
                messages.outputsExpiring(
                        session, event.sessionId(), event.sessions(), event.deletedFrom(), event.keptDays()));
    }

    /** A machine's app is too old to take work and can't update itself: once for each oldest supported release. */
    @NoticeListener
    void on(HostUpdateNeeded event) {
        owners.ownerOf(event.hostId())
                .ifPresent(ownerId -> notifier.tell(
                        ownerId,
                        NotificationKind.AGENT_UPDATE_NEEDED,
                        "agent-update:" + event.hostId() + ":" + event.version() + ":" + event.state(),
                        messages.updateNeeded(nameOf(ownerId, event.hostId()), event.hostId(), event.message())));
    }

    /** An event's amount, in the account's currency (ADR 0066): what everything of theirs is in. */
    private Money money(UUID userId, long minorUnits) {
        return profiles.of(userId).money(minorUnits);
    }

    private String nameOf(UUID ownerId, UUID hostId) {
        return owners.ownedBy(ownerId).stream()
                .filter(host -> host.id().equals(hostId))
                .map(HostOwners.OwnedHost::name)
                .findFirst()
                .orElse("Your laptop");
    }

    /** At most one message and one email for each session, however often its credit dips under 10 minutes. */
    @NoticeListener
    void on(SessionLowOnCredit event) {
        var session = outcome(event.sessionId());
        if (session == null || session.startedAt() == null || isFinal(session)) {
            return;
        }
        notifier.tell(
                session.renterId(),
                NotificationKind.LOW_CREDIT,
                "low-credit:" + event.sessionId(),
                messages.lowCredit(session));
    }

    /** An attempt lost its host: the renter is told it is moving, and the host's owner that it went offline. */
    @NoticeListener
    void on(AttemptLost event) {
        var session = outcome(event.sessionId());
        if (session == null) {
            return;
        }
        var key = event.sessionId() + ":" + event.attempt();
        if (!STOPPED_WHEN_LOST.equals(session.endCode())) {
            // One that stops with its laptop, as its renter chose, says so in the message that it ended.
            notifier.tell(
                    session.renterId(), NotificationKind.HOST_LOST, "host-lost:" + key, messages.hostLost(session));
        }
        // An owner who took the laptop back or stopped it isn't told it went offline.
        if (sessions.endedByItsOwner(event.sessionId(), event.attempt())) {
            return;
        }
        sessions.hostOfAttempt(event.sessionId(), event.attempt())
                .ifPresent(hostId -> owners.ownerOf(hostId)
                        .ifPresent(ownerId -> notifier.tell(
                                ownerId,
                                NotificationKind.MACHINE_OFFLINE,
                                "machine-offline:" + key,
                                messages.machineOffline(nameOf(ownerId, hostId), hostId))));
    }

    private Outcome outcome(UUID sessionId) {
        var outcome = sessions.of(sessionId).orElse(null);
        if (outcome == null) {
            log.warn("Session {} is gone; nothing to tell", sessionId);
        }
        return outcome;
    }

    private static boolean isFinal(Outcome session) {
        return Set.of("COMPLETED", "FAILED", "CANCELLED", "NO_HOST_FREE", "ENDED_REFUNDED")
                .contains(session.state());
    }
}
