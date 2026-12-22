package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.identity.AccountStandings;
import com.idleo.controlplane.identity.Usernames;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Conversations as one of their sides is shown them. */
@Component
class ThreadViews {

    private final Conversations conversations;
    private final Usernames usernames;
    private final Flags flags;
    private final Preferences preferences;
    private final MessagePresence presence;
    private final AccountStandings standings;
    private final AccountProfiles profiles;

    ThreadViews(
            Conversations conversations,
            Usernames usernames,
            Flags flags,
            Preferences preferences,
            MessagePresence presence,
            AccountStandings standings,
            AccountProfiles profiles) {
        this.conversations = conversations;
        this.usernames = usernames;
        this.flags = flags;
        this.preferences = preferences;
        this.presence = presence;
        this.standings = standings;
        this.profiles = profiles;
    }

    /** A page of the list: no sessions and no presence, which show only inside a thread. */
    List<MessagesController.MessageThread> of(UUID user, List<Conversations.Overview> found) {
        var paused = flags.paused(Flag.MESSAGES);
        var restricted = conversations.restrictedUntil(user).orElse(null);
        var shown =
                usernames.shown(found.stream().map(one -> one.mine().other()).toList());
        var gpus = conversations.newestGpus(
                found.stream().map(one -> one.mine().id()).toList());
        return found.stream()
                .map(one -> view(
                        one,
                        shown.get(one.mine().other()),
                        gpus.get(one.mine().id()),
                        paused,
                        restricted,
                        List.of(),
                        null))
                .toList();
    }

    /** One conversation, with the sessions between them and whether the other side is here. */
    MessagesController.MessageThread one(Conversations.Mine mine) {
        var overview = conversations.overview(mine);
        var chips = conversations.chips(mine.id());
        var other = usernames.shown(List.of(mine.other())).get(mine.other());
        return view(
                overview,
                other,
                chips.isEmpty() ? null : chips.getFirst().gpu(),
                flags.paused(Flag.MESSAGES),
                conversations.restrictedUntil(mine.account()).orElse(null),
                chips.stream()
                        .map(chip ->
                                new MessagesController.ThreadSession(chip.sessionId(), chip.gpu(), chip.startedAt()))
                        .toList(),
                presence(overview, other));
    }

    /** Nothing where either blocks, turned it off, or the other account is held or gone. */
    private @Nullable String presence(Conversations.Overview overview, Usernames.@Nullable Shown other) {
        var mine = overview.mine();
        if (overview.blockedByMe()
                || overview.blockedByThem()
                || other == null
                || other.deleted()
                || standings.held(mine.other())
                || !preferences.onlineBetween(mine.account(), mine.other())) {
            return null;
        }
        return presence.of(mine.other(), profiles.of(mine.account()).zone());
    }

    private static MessagesController.MessageThread view(
            Conversations.Overview found,
            Usernames.@Nullable Shown other,
            @Nullable String gpu,
            boolean paused,
            java.time.@Nullable Instant restricted,
            List<MessagesController.ThreadSession> sessions,
            @Nullable String presence) {
        var mine = found.mine();
        var last = found.last();
        return new MessagesController.MessageThread(
                mine.id(),
                mine.me().value(),
                other == null || other.deleted()
                        ? new MessagesController.MessageOther(null, true)
                        : new MessagesController.MessageOther(other.username(), false),
                gpu,
                last == null
                        ? null
                        : new MessagesController.ThreadMessage(
                                last.id(),
                                last.sender() == mine.me(),
                                last.kind(),
                                last.body(),
                                last.sessionId(),
                                last.createdAt(),
                                last.editedAt(),
                                last.deletedAt() != null,
                                null,
                                List.of(),
                                found.lastState(),
                                found.lastSeenAt()),
                found.unread(),
                found.blockedByMe(),
                found.blockedByThem(),
                paused,
                restricted,
                mine.thread().activeAt(),
                sessions,
                found.kept().pinned(),
                found.kept().mutedUntil(),
                found.kept().archived(),
                found.kept().markedUnread(),
                found.readUpTo(),
                presence);
    }
}
