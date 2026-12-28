package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.Money;
import com.idleo.controlplane.MoneyText;
import com.idleo.controlplane.When;
import com.idleo.controlplane.scheduling.GpuFree;
import com.idleo.controlplane.sessions.SessionOutcomes.Outcome;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The words of each kind of message, in the voice of web/DESIGN.md: what happened, then what to do. Money is
 * {@link Rupees}, the same figures the screens show.
 */
@Component
class Messages {

    private static final String SESSION_ENDED_FALLBACK = "Your session";

    private final EndingWords endings;

    Messages(EndingWords endings) {
        this.endings = endings;
    }

    Message completed(Outcome session, Money charged) {
        return new Message(
                service(session) + " finished",
                "It cost " + MoneyText.format(charged) + ". Your outputs are ready to download.",
                sessionLink(session.sessionId()) + "#outputs");
    }

    Message failed(Outcome session, Money charged) {
        var why = endings.of(session.endCode() == null ? "job_failed" : session.endCode());
        var charge = charged.isZero() ? "You weren't charged." : "It cost " + MoneyText.format(charged) + ".";
        return new Message(
                service(session) + " didn't finish",
                why.sentence() + " " + charge + " " + why.next(),
                sessionLink(session.sessionId()));
    }

    /** Stopped by an admin (ADR 0027): it didn't finish, and it cost only the minutes it ran. */
    Message stoppedByUs(Outcome session, Money charged) {
        var why = endings.of("operator_stopped");
        var charge = charged.isZero() ? "You weren't charged." : "It cost " + MoneyText.format(charged) + ".";
        return new Message(
                service(session) + " didn't finish",
                why.sentence() + " " + charge + " " + why.next(),
                sessionLink(session.sessionId()));
    }

    /** Stopped by the credit running out or by the renter's spending cap; {@code reason} says which. */
    Message stopped(Outcome session, String reason, Money charged) {
        var why = endings.of(reason);
        var title = reason.equals("max_spend_reached")
                ? "Stopped: it reached your spending cap"
                : "Stopped: your credit ran out";
        return new Message(
                title,
                service(session) + ": " + why.sentence() + " It cost " + MoneyText.format(charged) + ". " + why.next(),
                sessionLink(session.sessionId()));
    }

    /** An admin answered the renter's report: what was given back, if anything, and the admin's words. */
    Message reportAnswered(Outcome session, @Nullable Money refund, String reason) {
        var which = session.serviceName() == null
                ? "your report on a session"
                : "your report on a " + session.serviceName() + " session";
        var outcome = refund == null
                ? "We looked into " + which + " and didn't give anything back."
                : "We've given " + MoneyText.format(refund) + " back to your credit after " + which
                        + ". It doesn't expire.";
        return new Message("Your report was answered", outcome + " " + reason, "/account/reports/");
    }

    Message ratingWanted(Outcome session) {
        return new Message(
                session.serviceName() == null
                        ? "How was your session?"
                        : "How was your " + session.serviceName() + " session?",
                "Rate it in one tap. It helps us look after hosts, and the host never sees who rated.",
                sessionLink(session.sessionId()));
    }

    Message lowCredit(Outcome session) {
        return new Message(
                "Your credit is running low",
                service(session) + " has under 10 minutes of credit left. When it runs out the session is stopped,"
                        + " and what's in its outputs folder is saved if there's time.",
                sessionLink(session.sessionId()));
    }

    Message noHostFree(Outcome session) {
        var why = endings.of(session.endCode() == null ? "no_candidate" : session.endCode());
        return new Message(
                "No GPU was free",
                why.sentence() + " You weren't charged. " + why.next(),
                sessionLink(session.sessionId()));
    }

    /** The GPU a renter asked to hear about: free now, and held for nobody (ADR 0087). */
    Message gpuFree(GpuFree gpu) {
        return new Message(
                "A GPU you wait for is free",
                gpu.model() + ", " + Math.round(gpu.gpuMemoryMb() / 1024.0) + " GB, at "
                        + MoneyText.format(gpu.price().perHour())
                        + " an hour. It isn't held for you, so rent it before someone else does. We tell you once: ask again"
                        + " if you miss it.",
                "/browse/?id=" + gpu.gpu());
    }

    Message hostLost(Outcome session) {
        return new Message(
                "Your session is moving to another GPU",
                service(session)
                        + "'s laptop went offline. We're finding a similar GPU at the same price or less. It carries on from its last"
                        + " checkpoint if it saved one, and starts again if it didn't. Minutes lost with the laptop aren't charged.",
                sessionLink(session.sessionId()));
    }

    /** To a machine's owner, who never sees the renter or what they ran. */
    Message machineOffline(String machineName, UUID hostId) {
        return new Message(
                        machineName + " went offline during a session",
                        "It was running a session when it lost its connection, so that session has left it."
                                + " Check that it's on and connected; it takes new work again once it is.",
                        "/laptop/?id=" + hostId)
                .onHostSite();
    }

    /** A payout left for the host (ADR 0040): to their UPI ID in India, and to their bank anywhere else (ADR 0066). */
    Message payoutProcessed(Money net, Money tds, boolean india) {
        if (!india) {
            return new Message(
                            MoneyText.format(net) + " is on its way to your bank",
                            "This week's payout left us for the bank account you gave our payment partner. Most banks"
                                    + " show it within a few working days.",
                            EARNINGS)
                    .onHostSite();
        }
        var tax = tds.isZero()
                ? ""
                : " " + MoneyText.format(tds) + " was deducted as tax at source and is paid to the government in your"
                        + " PAN's name.";
        return new Message(
                        MoneyText.format(net) + " is on its way to your UPI ID",
                        "This week's payout left us for your UPI ID. Most banks show it within minutes." + tax,
                        EARNINGS)
                .onHostSite();
    }

    /** A payout came back: it never left, or the bank sent it back (ADR 0040). {@code why} is the plain words. */
    Message payoutReturned(Money net, boolean reversed, String why) {
        return new Message(
                        reversed
                                ? "Your bank sent back a payout of " + MoneyText.format(net)
                                : "A payout of " + MoneyText.format(net) + " didn't go through",
                        why,
                        reversed ? PAYOUT_DETAILS : EARNINGS)
                .onHostSite();
    }

    /** The UPI ID payouts go to changed: the next payout waits until {@code holdUntil} (ADR 0040). */
    Message payoutMethodChanged(java.time.Instant holdUntil) {
        return new Message(
                        "Your payout UPI ID was changed",
                        "Your payout UPI ID was changed. Not you? Contact us. No payout goes to the new UPI ID before "
                                + When.time(holdUntil) + ".",
                        PAYOUT_DETAILS)
                .onHostSite();
    }

    /** Earnings already paid out were refunded to a renter after a report (ADR 0040); never names the renter. */
    Message clawedBack(Money amount, Money owed, UUID sessionId, java.time.Instant at) {
        var how = (owed.isZero()
                        ? "It was taken from your earnings that haven't been paid yet."
                        : MoneyText.format(amount.minus(owed))
                                + " was taken from your earnings that haven't been paid"
                                + " yet, and " + MoneyText.format(owed) + " comes out of what you earn next, before"
                                + " your next payout.")
                + " Nothing is taken from your bank account.";
        return new Message(
                        "Recovered: refund for session " + sessionId.toString().substring(0, 8) + " on "
                                + When.shortDay(at),
                        "A renter's report about this session was decided in their favour after its earnings were paid out, so"
                                + " your share of " + MoneyText.format(amount) + " was refunded to them. " + how,
                        EARNINGS)
                .onHostSite();
    }

    /** A top-up was paid (ADR 0039). */
    Message topUpConfirmed(Money amount) {
        return new Message(
                MoneyText.format(amount) + " was added to your credit",
                "Your top-up went through. Its receipt is on Credit, and credit you buy doesn't expire.",
                "/credit/");
    }

    /** Free credit from an admin, or with the invite they used (ADR 0083). */
    Message freeCreditAdded(Money amount) {
        return new Message(
                MoneyText.format(amount) + " of free credit was added",
                "Your next sessions use it before any credit you buy. Credit shows how much is left and when it expires.",
                "/credit/");
    }

    /** What an owner's machines earned from a Monday to its Sunday. */
    Message weeklyEarnings(java.time.LocalDate weekStart, Money net, int machines) {
        return new Message(
                        "You earned " + MoneyText.format(net) + " last week",
                        "That's from " + DAY.format(weekStart) + " to " + DAY.format(weekStart.plusDays(6)) + ", on "
                                + (machines == 1 ? "one laptop" : machines + " laptops")
                                + ". Earnings shows each session.",
                        EARNINGS)
                .onHostSite();
    }

    /**
     * Messages from a renter or a host, unread for a while (ADR 0078): who and how many, never what they say, since an
     * email leaves IdleO.
     */
    Message messagesWaiting(java.util.UUID threadId, @Nullable String from, int unread, boolean toHost) {
        var who = from == null ? "someone whose account is closed" : "@" + from;
        var message = new Message(
                (unread == 1 ? "A new message from " : unread + " new messages from ") + who,
                "Read " + (unread == 1 ? "it" : "them") + " and reply on IdleO. You can turn these emails off on"
                        + " Account, under notifications.",
                "/messages/?thread=" + threadId);
        return toHost ? message.onHostSite() : message;
    }

    /** A sign-in from somewhere new: what it was, when, and what to do if it wasn't them. */
    Message newDevice(String device, java.time.Instant at) {
        return new Message(
                "New sign-in to your account",
                device + " signed in on " + When.time(at)
                        + ". If that was you, there's nothing to do. Not you? Sign out everywhere on Account, and revoke"
                        + " any API key you don't know.",
                "/account/");
    }

    /** The key's name is the person's own words, so it stays out of the title and in quotes. */
    Message apiKeyMade(String name, java.time.Instant at) {
        return new Message(
                "New API key made",
                "The key \"" + name + "\" was made on " + When.time(at)
                        + ". If that was you, there's nothing to do. Not you? Revoke it on Account, then sign out"
                        + " everywhere.",
                "/account/");
    }

    Message apiKeyUnused(String name, java.time.Instant since) {
        return new Message(
                "An API key you no longer use",
                "Nothing has used the key \"" + name + "\" since " + When.time(since)
                        + ", and it still opens your account. If you don't need it, revoke it on Account.",
                "/account/");
    }

    /** A way into the account was added, removed or changed (ADR 0068). */
    Message waysInChanged(String way, String change, java.time.Instant at) {
        var what = switch (way) {
            case "google" -> "Google";
            case "email" -> "Your email";
            case "password" -> change.equals("added") ? "A password" : "Your password";
            default -> "Your phone number";
        };
        var happened = switch (change) {
            case "added" -> " was added as a way to sign in";
            case "removed" -> " was removed as a way to sign in";
            default -> " was changed";
        };
        return new Message(
                "A way to sign in changed",
                what + happened + " on " + When.time(at)
                        + ". If that was you, there's nothing to do. Not you? Sign out everywhere on Account, then write"
                        + " to us from Help.",
                "/account/");
    }

    /** Outputs about to be deleted; {@code session} only when it's the one. */
    Message outputsExpiring(
            @Nullable Outcome session, UUID sessionId, int sessions, java.time.Instant deletedFrom, long keptDays) {
        var day = When.day(deletedFrom);
        var which = sessions == 1
                ? (session == null ? SESSION_ENDED_FALLBACK : service(session)) + ": its outputs are"
                : "The outputs of " + sessions + " sessions are";
        return new Message(
                "Download your outputs before " + day,
                which + " deleted from " + day + ", " + keptDays
                        + " days after a session ends. Download what you want to keep.",
                sessions == 1 ? sessionLink(sessionId) + "#outputs" : "/sessions/");
    }

    /** A machine that takes no new work because of its app's version (ADR 0094), and {@code why}. */
    Message updateNeeded(String machineName, UUID hostId, @Nullable String why) {
        return new Message(
                        machineName + " needs an update",
                        (why == null ? "Its IdleO app is too old to take new work." : why)
                                + " If it doesn't update itself, download IdleO again and run it on that laptop; it stays"
                                + " linked to your account.",
                        "/laptop/?id=" + hostId)
                .onHostSite();
    }

    private static final java.time.format.DateTimeFormatter DAY =
            java.time.format.DateTimeFormatter.ofPattern("d MMMM", java.util.Locale.ENGLISH);
    private static final String EARNINGS = "/earnings/";
    private static final String PAYOUT_DETAILS = "/payout-details/";

    private static String service(Outcome session) {
        return session.serviceName() == null ? SESSION_ENDED_FALLBACK : session.serviceName();
    }

    private static String sessionLink(UUID sessionId) {
        return "/session/?id=" + sessionId;
    }

    /** A renter's own image blocked after its check (ADR 0042): what, why, and that nothing not started was charged. */
    Message imageBlocked(String reference, String reason) {
        var why = "admin".equals(reason)
                ? "We've blocked it. If you think it's a mistake, write to us from Help."
                : "A newer check found software in it that isn't allowed on IdleO (the acceptable use policy).";
        return new Message(
                "Your image was blocked",
                reference + " can't run on IdleO any more. " + why
                        + " Sessions of it that hadn't started were cancelled, and you weren't charged for them.",
                "/account/images/");
    }
}
