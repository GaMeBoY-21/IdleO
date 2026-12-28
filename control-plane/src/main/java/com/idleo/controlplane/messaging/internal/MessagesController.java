package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.IdempotentRequests;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.ValkeyHints;
import com.idleo.controlplane.identity.CallingKeys;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Messages between a renter and a host (ADR 0078). A thread that isn't the caller's is {@code not-found}, never 403.
 * Reading, blocking and reporting work while the {@code messages} switch is paused; sending doesn't.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/v1/messages")
class MessagesController {

    static final String IDEMPOTENCY_TABLE = "messaging.idempotency_keys";

    private final Conversations conversations;
    private final MessageViews views;
    private final ThreadViews threadViews;
    private final MessagePresence presence;
    private final MessageReports reports;
    private final Flags flags;
    private final IdempotentRequests idempotency;
    private final MessageStreams streams;
    private final CallingKeys keys;
    private final MessageSeal seal;
    private final TransactionTemplate transactions;
    private final JsonMapper json;

    MessagesController(
            Conversations conversations,
            MessageViews views,
            ThreadViews threadViews,
            MessagePresence presence,
            MessageReports reports,
            Flags flags,
            IdempotentRequests idempotency,
            MessageStreams streams,
            MessageSeal seal,
            TransactionTemplate transactions,
            JsonMapper json,
            CallingKeys keys) {
        this.keys = keys;
        this.conversations = conversations;
        this.views = views;
        this.threadViews = threadViews;
        this.presence = presence;
        this.reports = reports;
        this.flags = flags;
        this.idempotency = idempotency;
        this.streams = streams;
        this.seal = seal;
        this.transactions = transactions;
        this.json = json;
    }

    /**
     * The other side, as everyone sees them.
     *
     * @param username their username; null once their account is deleted, or while an admin has them choose again
     * @param deleted whether their account was deleted: shown as "Deleted account"
     */
    record MessageOther(@Nullable String username, boolean deleted) {}

    /** A session between them: the chip "about session #8f2a · RTX 4080 Laptop". */
    record ThreadSession(UUID sessionId, @Nullable String gpu, Instant startedAt) {}

    /**
     * One message.
     *
     * @param mine whether the caller sent it
     * @param kind {@code text}; {@code renamed}: the line "now @body", once, when its sender changed their username; or
     *     {@code erased}: its sender's account was deleted, and its words with it (the body is empty)
     * @param sessionId the session it's about, when the sender picked one
     * @param editedAt when its words were last changed by their writer
     * @param deleted whether its writer deleted it for both: shown as "Message deleted" (its kind is {@code erased})
     * @param replyTo the message it quotes
     * @param state on the caller's own messages, the tick: {@code sent} (the server has it), {@code delivered} (an app
     *     of theirs received it) or {@code seen}
     * @param seenAt when it was seen, when that's known
     */
    record ThreadMessage(
            UUID id,
            boolean mine,

            @Schema(allowableValues = {"text", "renamed", "erased"})
            String kind,

            String body,
            @Nullable UUID sessionId,
            Instant createdAt,
            @Nullable Instant editedAt,
            boolean deleted,
            @Nullable QuotedMessage replyTo,
            List<MessageReaction> reactions,

            @Schema(allowableValues = {"sent", "delivered", "seen"}) @Nullable
            String state,

            @Nullable Instant seenAt) {}

    /**
     * The message another quotes, read as it is now.
     *
     * @param body its words; null when it was deleted, hidden or erased: shown as "Message deleted"
     */
    record QuotedMessage(UUID id, boolean mine, @Nullable String body) {}

    /** One side's reaction to a message. */
    record MessageReaction(String emoji, boolean mine) {}

    /**
     * A thread as the caller sees it.
     *
     * @param me which side the caller is on: {@code renter}, or {@code host} (the account that owns the laptops)
     * @param gpu the GPU of their newest session, the context beside their username
     * @param unread the other side's messages the caller hasn't read, up to 100
     * @param blockedByMe whether the caller blocked them: nothing can be sent until they unblock
     * @param blockedByThem whether they blocked the caller
     * @param paused whether sending is paused for everyone (the {@code messages} switch)
     * @param restrictedUntil until when Trust &amp; Safety has stopped the caller sending, when it has
     * @param sessions the sessions between them, newest first; only on a single thread's read
     * @param pinned whether the caller pinned it
     * @param mutedUntil until when the caller muted it, far in the future for always
     * @param archived whether the caller archived it
     * @param markedUnread whether the caller marked it unread
     * @param readUpTo how far the caller has read: the unread ones start after it
     * @param presence {@code online} or {@code today} (active today), when both show it; only on a single thread's read
     */
    record MessageThread(
            UUID id,
            @Schema(allowableValues = {"renter", "host"}) String me,
            MessageOther other,
            @Nullable String gpu,
            @Nullable ThreadMessage lastMessage,
            int unread,
            boolean blockedByMe,
            boolean blockedByThem,
            boolean paused,
            @Nullable Instant restrictedUntil,
            Instant activeAt,
            List<ThreadSession> sessions,
            boolean pinned,
            @Nullable Instant mutedUntil,
            boolean archived,
            boolean markedUnread,
            @Nullable UUID readUpTo,

            @Schema(allowableValues = {"online", "today"}) @Nullable
            String presence) {}

    record MessageThreadList(
            List<MessageThread> threads, @Nullable String nextCursor) {}

    /** A page of a thread, newest first; {@code nextCursor} reads older ones. */
    record ThreadMessages(
            List<ThreadMessage> messages, @Nullable String nextCursor) {}

    record SendMessageRequest(
            @NotNull @Size(max = 8000) String body,
            @Nullable UUID sessionId,
            @Nullable UUID replyTo) {}

    record MarkReadRequest(@NotNull UUID upTo) {}

    /**
     * @param reason {@code spam}, {@code abuse}, {@code pay_outside} (asking to pay or talk outside IdleO),
     *     {@code unsafe_or_illegal} or {@code other}
     * @param messageId one of their messages, when it's about one
     */
    record ReportMessagesRequest(
            @NotNull @Schema(allowableValues = {"spam", "abuse", "pay_outside", "unsafe_or_illegal", "other"})
            String reason,

            @Nullable UUID messageId,
            @Nullable @Size(max = 1000) String details) {}

    record MessageReportCreated(UUID id) {}

    /** Every thread's unread messages together, up to 99: the nav's count. */
    record UnreadMessages(int unread) {}

    /**
     * The caller's threads, the pinned first and then the most recently active; {@code archived} reads the archived ones
     * instead.
     */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/threads")
    MessageThreadList threads(
            @AuthenticationPrincipal CurrentUser user,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit,
            @RequestParam(defaultValue = "false") boolean archived) {
        var page = conversations.list(user.id(), cursor, limit, archived);
        return new MessageThreadList(threadViews.of(user.id(), page.threads()), page.nextCursor());
    }

    /** One thread, with the sessions between them. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/threads/{id}")
    MessageThread thread(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return threadViews.one(conversations.find(id, user.id()).orElseThrow(MessagesController::notFound));
    }

    /** The thread a session of the caller's belongs to: "Message the host" and "Message the renter". */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/sessions/{sessionId}")
    MessageThread forSession(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID sessionId) {
        return threadViews.one(
                conversations.forSession(sessionId, user.id()).orElseThrow(MessagesController::notFound));
    }

    /** A page of the thread's messages, newest first; {@code before} is the last page's {@code nextCursor}. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/threads/{id}/messages")
    ThreadMessages messages(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @RequestParam(required = false) @Nullable UUID before,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
        var lines = conversations.messages(mine.id(), before, limit + 1, mine.me());
        var shown = lines.size() > limit ? lines.subList(0, limit) : lines;
        return new ThreadMessages(
                views.of(mine, shown),
                lines.size() > limit ? shown.getLast().id().toString() : null);
    }

    /**
     * Sends a message, with an Idempotency-Key. 422 {@code message-holds-contact-details} (with {@code kind}) for
     * anything that looks like contact details or a way to pay; 409 {@code messages-blocked}; 403
     * {@code messages-restricted} (with {@code until}); 429 {@code too-many-messages}; 503 {@code paused} while the
     * {@code messages} switch is.
     */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/threads/{id}/messages")
    ResponseEntity<String> send(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @RequestHeader(name = IdempotentRequests.HEADER, required = false) @Nullable String idempotencyKey,
            @Valid @RequestBody SendMessageRequest request) {
        // The key's record never holds the words (ADR 0079): it knows the request by a keyed fingerprint and keeps only
        // the message's id, and a repeat's answer is rebuilt from the sealed message.
        var claim = idempotency.claim(
                IDEMPOTENCY_TABLE,
                user.id(),
                idempotencyKey,
                seal.fingerprint(json.writeValueAsString(request)),
                false);
        if (claim instanceof IdempotentRequests.Claim.Replay replay) {
            return resent(user.id(), id, replay.response());
        }
        var key = ((IdempotentRequests.Claim.Proceed) claim).key();
        var location = URI.create("/v1/messages/threads/" + id + "/messages");
        try {
            return Objects.requireNonNull(transactions.execute(status -> {
                flags.require(Flag.MESSAGES);
                var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
                var sent = conversations.send(mine, user.id(), request.body(), request.sessionId(), request.replyTo());
                idempotency.finish(
                        IDEMPOTENCY_TABLE,
                        user.id(),
                        key,
                        HttpStatus.CREATED.value(),
                        location.toString(),
                        sent.id().toString());
                ValkeyHints.afterCommit(() -> presence.stoppedTyping(mine.other(), mine.id()));
                streams.changed(Set.of(user.id(), mine.other()));
                return answer(HttpStatus.CREATED, location, view(mine, sent));
            }));
        } catch (RuntimeException failure) {
            idempotency.release(IDEMPOTENCY_TABLE, user.id(), key);
            throw failure;
        }
    }

    /** A repeated send: the first one's answer, rebuilt from the message its record names. */
    private ResponseEntity<String> resent(UUID user, UUID threadId, ResponseEntity<String> first) {
        var mine = conversations.find(threadId, user).orElseThrow(MessagesController::notFound);
        var line = conversations
                .message(mine, UUID.fromString(Objects.requireNonNull(first.getBody())))
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "That message isn't there any more."));
        return answer(first.getStatusCode(), first.getHeaders().getLocation(), view(mine, line));
    }

    private ResponseEntity<String> answer(HttpStatusCode status, @Nullable URI location, ThreadMessage message) {
        var builder = ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON);
        if (location != null) {
            builder.location(location);
        }
        return builder.body(json.writeValueAsString(message));
    }

    private ThreadMessage view(Conversations.Mine mine, Conversations.Line line) {
        return views.of(mine, List.of(line)).getFirst();
    }

    /** Marks the thread read up to one of its messages; read positions never move back. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/threads/{id}/read")
    ResponseEntity<Void> markRead(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody MarkReadRequest request) {
        var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
        var ticked = conversations.markRead(mine, request.upTo());
        streams.changed(ticked ? Set.of(user.id(), mine.other()) : Set.of(user.id()));
        return ResponseEntity.noContent().build();
    }

    /** Blocks them: nothing more can be sent either way; both can still read what's there. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PutMapping("/threads/{id}/block")
    MessageThread block(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
        conversations.block(mine);
        presence.stoppedTyping(mine.other(), mine.id());
        presence.stoppedTyping(user.id(), mine.id());
        streams.changed(Set.of(user.id(), mine.other()));
        return threadViews.one(mine);
    }

    /** Takes the caller's block away; theirs, if they blocked too, stays. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @DeleteMapping("/threads/{id}/block")
    MessageThread unblock(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
        conversations.unblock(mine);
        streams.changed(Set.of(user.id(), mine.other()));
        return threadViews.one(mine);
    }

    /**
     * Reports the thread, or one of their messages in it, with an Idempotency-Key: Trust &amp; Safety reads it within a
     * day. 409 {@code report-already-open} while the caller's last report of it waits.
     */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/threads/{id}/reports")
    ResponseEntity<String> report(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @RequestHeader(name = IdempotentRequests.HEADER, required = false) @Nullable String idempotencyKey,
            @Valid @RequestBody ReportMessagesRequest request) {
        return idempotency.execute(IDEMPOTENCY_TABLE, user.id(), idempotencyKey, request, () -> {
            var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
            var report = reports.report(mine, user.id(), request.reason(), request.messageId(), request.details());
            return ResponseEntity.created(URI.create("/v1/messages/threads/" + id))
                    .body(new MessageReportCreated(report));
        });
    }

    /** The nav's count of unread messages. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/unread")
    UnreadMessages unread(@AuthenticationPrincipal CurrentUser user) {
        return new UnreadMessages(conversations.unreadTotal(user.id()));
    }

    /** The live view: the unread count, on connect and whenever anything in the caller's threads changes. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @ApiResponse(
            responseCode = "200",
            description = "Server-Sent Events. `event: messages` carries the unread count and what no app of the"
                    + " caller's has acknowledged (MessagesEvent): sent on connect, then whenever a thread of the"
                    + " caller's changes; read the threads again then. `event: typing` carries"
                    + " {\"threads\":[{\"threadId\",\"forMillis\"}]}, the conversations someone is typing in now. A comment"
                    + " line keeps a quiet stream open. The stream closes after 10 minutes: reconnect with a fresh token."
                    + " At most 4 open at once (too-many-streams).",
            content =
                    @Content(
                            mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                            schema = @Schema(implementation = MessageStreams.MessagesEvent.class)))
    ResponseEntity<SseEmitter> events(@AuthenticationPrincipal CurrentUser user, Authentication authentication) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(streams.open(
                        user.id(),
                        keys.of(authentication).map(CallingKeys.CallingKey::id).orElse(null)));
    }

    private static ApiProblem notFound() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's no such conversation.");
    }
}
