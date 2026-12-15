package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.IdempotentRequests;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.Usernames;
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
    private final MessageReports reports;
    private final Usernames usernames;
    private final Flags flags;
    private final IdempotentRequests idempotency;
    private final MessageStreams streams;
    private final MessageSeal seal;
    private final TransactionTemplate transactions;
    private final JsonMapper json;

    MessagesController(
            Conversations conversations,
            MessageReports reports,
            Usernames usernames,
            Flags flags,
            IdempotentRequests idempotency,
            MessageStreams streams,
            MessageSeal seal,
            TransactionTemplate transactions,
            JsonMapper json) {
        this.conversations = conversations;
        this.reports = reports;
        this.usernames = usernames;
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
     */
    record ThreadMessage(
            UUID id,
            boolean mine,

            @Schema(allowableValues = {"text", "renamed", "erased"})
            String kind,

            String body,
            @Nullable UUID sessionId,
            Instant createdAt) {}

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
            List<ThreadSession> sessions) {}

    record MessageThreadList(
            List<MessageThread> threads, @Nullable String nextCursor) {}

    /** A page of a thread, newest first; {@code nextCursor} reads older ones. */
    record ThreadMessages(
            List<ThreadMessage> messages, @Nullable String nextCursor) {}

    record SendMessageRequest(
            @NotNull @Size(max = 8000) String body,
            @Nullable UUID sessionId) {}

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

    /** The caller's threads, most recently active first. */
    @GetMapping("/threads")
    MessageThreadList threads(
            @AuthenticationPrincipal CurrentUser user,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
        var page = conversations.list(user.id(), cursor, limit);
        var paused = flags.paused(Flag.MESSAGES);
        var restricted = conversations.restrictedUntil(user.id()).orElse(null);
        var shown = usernames.shown(
                page.threads().stream().map(found -> found.mine().other()).toList());
        var gpus = conversations.newestGpus(
                page.threads().stream().map(found -> found.mine().id()).toList());
        return new MessageThreadList(
                page.threads().stream()
                        .map(found -> view(
                                found,
                                shown.get(found.mine().other()),
                                gpus.get(found.mine().id()),
                                paused,
                                restricted,
                                List.of()))
                        .toList(),
                page.nextCursor());
    }

    /** One thread, with the sessions between them. */
    @GetMapping("/threads/{id}")
    MessageThread thread(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return read(conversations.find(id, user.id()).orElseThrow(MessagesController::notFound), user.id());
    }

    /** The thread a session of the caller's belongs to: "Message the host" and "Message the renter". */
    @GetMapping("/sessions/{sessionId}")
    MessageThread forSession(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID sessionId) {
        return read(
                conversations.forSession(sessionId, user.id()).orElseThrow(MessagesController::notFound), user.id());
    }

    /** A page of the thread's messages, newest first; {@code before} is the last page's {@code nextCursor}. */
    @GetMapping("/threads/{id}/messages")
    ThreadMessages messages(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @RequestParam(required = false) @Nullable UUID before,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
        var lines = conversations.messages(mine.id(), before, limit + 1, false);
        var shown = lines.size() > limit ? lines.subList(0, limit) : lines;
        return new ThreadMessages(
                shown.stream().map(line -> message(line, mine)).toList(),
                lines.size() > limit ? shown.getLast().id().toString() : null);
    }

    /**
     * Sends a message, with an Idempotency-Key. 422 {@code message-holds-contact-details} (with {@code kind}) for
     * anything that looks like contact details or a way to pay; 409 {@code messages-blocked}; 403
     * {@code messages-restricted} (with {@code until}); 429 {@code too-many-messages}; 503 {@code paused} while the
     * {@code messages} switch is.
     */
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
                var sent = conversations.send(mine, user.id(), request.body(), request.sessionId());
                idempotency.finish(
                        IDEMPOTENCY_TABLE,
                        user.id(),
                        key,
                        HttpStatus.CREATED.value(),
                        location.toString(),
                        sent.id().toString());
                streams.changed(Set.of(user.id(), mine.other()));
                return answer(HttpStatus.CREATED, location, message(sent, mine));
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
                .message(threadId, UUID.fromString(Objects.requireNonNull(first.getBody())))
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "That message isn't there any more."));
        return answer(first.getStatusCode(), first.getHeaders().getLocation(), message(line, mine));
    }

    private ResponseEntity<String> answer(HttpStatusCode status, @Nullable URI location, ThreadMessage message) {
        var builder = ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON);
        if (location != null) {
            builder.location(location);
        }
        return builder.body(json.writeValueAsString(message));
    }

    /** Marks the thread read up to one of its messages; read positions never move back. */
    @PostMapping("/threads/{id}/read")
    ResponseEntity<Void> markRead(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody MarkReadRequest request) {
        var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
        conversations.markRead(mine, request.upTo());
        streams.changed(Set.of(user.id()));
        return ResponseEntity.noContent().build();
    }

    /** Blocks them: nothing more can be sent either way; both can still read what's there. */
    @PutMapping("/threads/{id}/block")
    MessageThread block(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
        conversations.block(mine);
        streams.changed(Set.of(user.id(), mine.other()));
        return read(mine, user.id());
    }

    /** Takes the caller's block away; theirs, if they blocked too, stays. */
    @DeleteMapping("/threads/{id}/block")
    MessageThread unblock(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        var mine = conversations.find(id, user.id()).orElseThrow(MessagesController::notFound);
        conversations.unblock(mine);
        streams.changed(Set.of(user.id(), mine.other()));
        return read(mine, user.id());
    }

    /**
     * Reports the thread, or one of their messages in it, with an Idempotency-Key: Trust &amp; Safety reads it within a
     * day. 409 {@code report-already-open} while the caller's last report of it waits.
     */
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
    @GetMapping("/unread")
    UnreadMessages unread(@AuthenticationPrincipal CurrentUser user) {
        return new UnreadMessages(conversations.unreadTotal(user.id()));
    }

    /** The live view: the unread count, on connect and whenever anything in the caller's threads changes. */
    @GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @ApiResponse(
            responseCode = "200",
            description = "Server-Sent Events. `event: messages` carries the unread count (MessagesEvent): sent on"
                    + " connect, then whenever a thread of the caller's changes; read the threads again then. A comment"
                    + " line keeps a quiet stream open. The stream closes after 10 minutes: reconnect with a fresh token."
                    + " At most 4 open at once (too-many-streams).",
            content =
                    @Content(
                            mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
                            schema = @Schema(implementation = MessageStreams.MessagesEvent.class)))
    ResponseEntity<SseEmitter> events(@AuthenticationPrincipal CurrentUser user) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(streams.open(user.id()));
    }

    private MessageThread read(Conversations.Mine mine, UUID user) {
        var overview = conversations.overview(mine);
        var chips = conversations.chips(mine.id());
        return view(
                overview,
                usernames.shown(List.of(mine.other())).get(mine.other()),
                chips.isEmpty() ? null : chips.getFirst().gpu(),
                flags.paused(Flag.MESSAGES),
                conversations.restrictedUntil(user).orElse(null),
                chips.stream()
                        .map(chip -> new ThreadSession(chip.sessionId(), chip.gpu(), chip.startedAt()))
                        .toList());
    }

    private static MessageThread view(
            Conversations.Overview found,
            Usernames.@Nullable Shown other,
            @Nullable String gpu,
            boolean paused,
            @Nullable Instant restricted,
            List<ThreadSession> sessions) {
        var mine = found.mine();
        return new MessageThread(
                mine.id(),
                mine.me().value(),
                other == null || other.deleted()
                        ? new MessageOther(null, true)
                        : new MessageOther(other.username(), false),
                gpu,
                found.last() == null ? null : message(found.last(), mine),
                found.unread(),
                found.blockedByMe(),
                found.blockedByThem(),
                paused,
                restricted,
                mine.thread().activeAt(),
                sessions);
    }

    static ThreadMessage message(Conversations.Line line, Conversations.Mine mine) {
        return new ThreadMessage(
                line.id(), line.sender() == mine.me(), line.kind(), line.body(), line.sessionId(), line.createdAt());
    }

    private static ApiProblem notFound() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's no such conversation.");
    }
}
