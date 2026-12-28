package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.OpenDuringMaintenance;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What's done with a message or a conversation once it's there (ADR 0082): edit, delete, react, search, and each side's
 * own pin, mute, archive and unread mark. Every one starts from the caller's own thread, so another person's is {@code
 * not-found}. Editing and reacting stop while the {@code messages} switch is paused; the rest goes on.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/v1/messages/threads/{id}")
class MessageActionsController {

    record EditMessageRequest(@NotNull @Size(max = 8000) String body) {}

    /**
     * Plain text in the contract, since a generated client has no name for an emoji; the server takes no other than
     * {@link MessageChanges#REACTIONS}.
     *
     * @param emoji one of 👍 ❤️ 😂 😮 🙏 ✅
     */
    record ReactRequest(@NotNull String emoji) {}

    /**
     * In a POST body, so what's looked for is in no URL and no log.
     *
     * @param before the last answer's {@code nextCursor}, to search older messages
     */
    record SearchMessagesRequest(
            @NotNull @Size(min = 1, max = 100) String q,
            @Nullable UUID before) {}

    /** Matches newest first; {@code nextCursor} searches on, when there's more of the conversation to read. */
    record MessageSearchResults(
            List<MessagesController.ThreadMessage> matches,
            @Nullable String nextCursor) {}

    /**
     * What to change; anything left out stays.
     *
     * @param mute {@code off}, {@code 8h}, {@code week} or {@code always}
     */
    record ConversationSettingsRequest(
            @Nullable Boolean pinned,

            @io.swagger.v3.oas.annotations.media.Schema(allowableValues = {"off", "8h", "week", "always"}) @Nullable
            String mute,

            @Nullable Boolean archived,
            @Nullable Boolean unread) {}

    private final Conversations conversations;
    private final MessageChanges changes;
    private final ThreadKeeping keeping;
    private final MessageViews views;
    private final ThreadViews threadViews;
    private final MessageStreams streams;
    private final Flags flags;

    MessageActionsController(
            Conversations conversations,
            MessageChanges changes,
            ThreadKeeping keeping,
            MessageViews views,
            ThreadViews threadViews,
            MessageStreams streams,
            Flags flags) {
        this.conversations = conversations;
        this.changes = changes;
        this.keeping = keeping;
        this.views = views;
        this.threadViews = threadViews;
        this.streams = streams;
        this.flags = flags;
    }

    /**
     * Changes the words of the caller's own message, up to 15 minutes after it was sent, checked as a send is (422
     * {@code message-holds-contact-details}).
     */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PatchMapping("/messages/{messageId}")
    MessagesController.ThreadMessage edit(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @Valid @RequestBody EditMessageRequest request) {
        flags.require(Flag.MESSAGES);
        var mine = mine(id, user);
        var line = changes.edit(mine, user.id(), messageId, request.body());
        streams.changed(Set.of(user.id(), mine.other()));
        return view(mine, line);
    }

    /**
     * Deletes a message: for the caller alone, any message at any time; with {@code everyone}, the caller's own, up to
     * an hour after it was sent.
     */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @DeleteMapping("/messages/{messageId}")
    ResponseEntity<Void> delete(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @RequestParam(defaultValue = "false") boolean everyone) {
        var mine = mine(id, user);
        if (everyone) {
            changes.deleteForBoth(mine, user.id(), messageId);
            streams.changed(Set.of(user.id(), mine.other()));
        } else {
            changes.deleteForMe(mine, messageId);
            streams.changed(Set.of(user.id()));
        }
        return ResponseEntity.noContent().build();
    }

    /** Puts the caller's one reaction on a message, in place of any they had. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PutMapping("/messages/{messageId}/reaction")
    MessagesController.ThreadMessage react(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @Valid @RequestBody ReactRequest request) {
        return reaction(user, id, messageId, request.emoji());
    }

    /** Takes the caller's reaction off. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @DeleteMapping("/messages/{messageId}/reaction")
    MessagesController.ThreadMessage unreact(
            @AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @PathVariable UUID messageId) {
        return reaction(user, id, messageId, null);
    }

    private MessagesController.ThreadMessage reaction(
            CurrentUser user, UUID id, UUID messageId, @Nullable String emoji) {
        flags.require(Flag.MESSAGES);
        var mine = mine(id, user);
        if (changes.react(mine, user.id(), messageId, emoji)) {
            streams.changed(Set.of(user.id(), mine.other()));
        }
        return view(
                mine,
                conversations
                        .message(mine, messageId)
                        .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "That message isn't there any more.")));
    }

    /** Looks for words in the conversation. A read, so it works in maintenance mode too. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/search")
    @OpenDuringMaintenance
    ResponseEntity<MessageSearchResults> search(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody SearchMessagesRequest request) {
        var mine = mine(id, user);
        var found = keeping.search(mine, request.q(), request.before());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new MessageSearchResults(
                        views.of(mine, found.matches()),
                        found.next() == null ? null : found.next().toString()));
    }

    /** How the caller keeps this conversation. The other side is never told. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PutMapping("/settings")
    MessagesController.MessageThread keep(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody ConversationSettingsRequest request) {
        var mine = mine(id, user);
        keeping.keep(mine, request.pinned(), request.mute(), request.archived(), request.unread());
        streams.changed(Set.of(user.id()));
        return threadViews.one(mine);
    }

    private Conversations.Mine mine(UUID threadId, CurrentUser user) {
        return conversations
                .find(threadId, user.id())
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such conversation."));
    }

    private MessagesController.ThreadMessage view(Conversations.Mine mine, Conversations.Line line) {
        return views.of(mine, List.of(line)).getFirst();
    }
}
