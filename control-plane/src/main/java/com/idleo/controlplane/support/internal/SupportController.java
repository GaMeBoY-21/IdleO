package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.IdempotentRequests;
import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.identity.OpenToHeldAccounts;
import com.idleo.controlplane.identity.OpenToWaitingUsers;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Messages to support, as the person sees them (ADR 0037). See the support module's documentation. */
@RestController
@ConditionalOnWebApplication
class SupportController {

    private final Tickets tickets;
    private final LegalSettings legal;
    private final IdempotentRequests idempotent;
    private final Attachments attachments;
    private final Bugs bugs;

    SupportController(
            Tickets tickets, LegalSettings legal, IdempotentRequests idempotent, Attachments attachments, Bugs bugs) {
        this.attachments = attachments;
        this.bugs = bugs;
        this.tickets = tickets;
        this.legal = legal;
        this.idempotent = idempotent;
    }

    /**
     * A message: its topic (one of {@code GET /v1/public/contact}'s), the words (plain text), where to answer, optionally
     * one of the person's own sessions or machines, a subject, their name and, for business, their organisation;
     * {@code attachments} are the person's own finished uploads made for support (signed in only), and {@code bug} what a
     * bug report says besides what happened; {@code website} is a field people never see, and {@code elapsedMs} how long
     * the page was open.
     */
    record NewTicket(
            @NotBlank String topic,
            @NotBlank @Size(max = 5000) String message,
            @NotBlank @Size(max = 254) String replyTo,
            @Nullable UUID sessionId,
            @Nullable UUID hostId,
            @Nullable @Size(max = 200) String website,
            @PositiveOrZero long elapsedMs,
            @Nullable @Size(max = 120) String subject,
            @Nullable @Size(max = 80) String name,
            @Nullable @Size(max = 120) String organisation,
            @Nullable @Size(max = 4) List<@NotNull UUID> attachments,
            @Nullable @Valid BugDetails bug) {}

    /**
     * What a bug report says besides what happened. {@code stops}: whether it stops them. {@code context}: what their
     * browser added, shown to them before sending; left out if they chose.
     */
    record BugDetails(
            @Schema(allowableValues = {"blocked", "workaround", "small"}) @Nullable
            String stops,

            @Nullable @Size(max = 2000) String expected,
            @Nullable @Size(max = 2000) String steps,
            @Nullable @Valid BugContext context) {

        Bugs.Report report() {
            return new Bugs.Report(
                    stops,
                    expected,
                    steps,
                    context == null
                            ? null
                            : new Bugs.Context(
                                    context.page,
                                    context.site,
                                    context.appVersion,
                                    context.browser,
                                    context.system,
                                    context.windowSize,
                                    context.language,
                                    context.errorType,
                                    context.traceId));
        }
    }

    /** Where a bug happened: the page's path alone, the app, the browser and the last error, never anything typed. */
    record BugContext(
            @Nullable @Size(max = 4000) String page,
            @Nullable @Size(max = 50) String site,
            @Nullable @Size(max = 100) String appVersion,
            @Nullable @Size(max = 2000) String browser,
            @Nullable @Size(max = 2000) String system,
            @Nullable @Size(max = 50) String windowSize,
            @Nullable @Size(max = 100) String language,
            @Nullable @Size(max = 200) String errorType,
            @Nullable @Size(max = 100) String traceId) {}

    /**
     * A new message as saved: its ticket, and {@code emailComing}, whether an email saying we have it is on its way (an
     * address gets at most one an hour).
     */
    record OpenedTicket(
            UUID id,
            long number,
            String topic,
            String status,
            @Nullable UUID sessionId,
            @Nullable UUID hostId,
            Instant createdAt,
            Instant updatedAt,
            @Nullable Instant dueAt,
            boolean emailComing) {}

    /** What one attempt at a message is, for its Idempotency-Key: the words, not how long the page was open. */
    private record Attempt(
            String topic,
            String message,
            String replyTo,
            @Nullable UUID sessionId,
            @Nullable UUID hostId,
            @Nullable String subject,
            @Nullable String name,
            @Nullable String organisation,
            @Nullable List<UUID> attachments,
            @Nullable BugDetails bug) {}

    /**
     * A ticket as its person sees it: number, topic, status, dates, what it's about, and when we answer by. {@code
     * progress} is a bug report's: received, working, fixed or closed.
     */
    record SupportTicket(
            UUID id,
            long number,
            String topic,
            String status,
            @Nullable UUID sessionId,
            @Nullable UUID hostId,
            Instant createdAt,
            Instant updatedAt,
            @Nullable Instant dueAt,
            @Nullable String subject,

            @Schema(allowableValues = {"received", "working", "fixed", "closed"}) @Nullable
            String progress) {

        static SupportTicket of(Tickets.StoredTicket ticket, @Nullable String progress) {
            return new SupportTicket(
                    ticket.id(),
                    ticket.number(),
                    ticket.topic(),
                    ticket.status(),
                    ticket.sessionId(),
                    ticket.hostId(),
                    ticket.createdAt(),
                    ticket.updatedAt(),
                    ticket.dueAt(),
                    ticket.subject(),
                    progress);
        }
    }

    record SupportAttachment(UUID id, String kind, String name, long sizeBytes) {}

    record SupportMessage(String author, String body, Instant createdAt, List<SupportAttachment> attachments) {}

    /** A link that downloads one file for a few minutes. */
    record SupportFileLink(java.net.URI url, Instant expiresAt) {}

    record SupportThread(SupportTicket ticket, List<SupportMessage> messages) {}

    record SupportTickets(List<SupportTicket> tickets) {}

    record Reply(
            @NotBlank @Size(max = 5000) String message,
            @Nullable @Size(max = 4) List<@NotNull UUID> attachments) {}

    /**
     * Sends a message to support, signed in or not: 202 with its number once it's saved, whatever email does; an email
     * with the number follows. With an {@code Idempotency-Key}, the same message sent twice makes one ticket.
     */
    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/v1/support/tickets")
    @ApiResponse(responseCode = "202", content = @Content(schema = @Schema(implementation = OpenedTicket.class)))
    ResponseEntity<?> open(
            @AuthenticationPrincipal @Nullable CurrentUser user,
            @RequestHeader(name = IdempotentRequests.HEADER, required = false) @Nullable String idempotencyKey,
            @Valid @RequestBody NewTicket request) {
        var userId = user == null ? null : user.id();
        Supplier<ResponseEntity<?>> send = () -> {
            var opened = tickets.open(
                    userId,
                    new Tickets.New(
                            request.topic(),
                            request.message(),
                            request.replyTo(),
                            request.sessionId(),
                            request.hostId(),
                            request.website(),
                            request.elapsedMs(),
                            request.subject(),
                            request.name(),
                            request.organisation(),
                            request.attachments() == null ? List.of() : request.attachments(),
                            request.bug() == null ? null : request.bug().report()));
            var ticket = opened.ticket();
            return ResponseEntity.status(HttpStatus.ACCEPTED)
                    .location(URI.create("/v1/support/tickets/" + ticket.id()))
                    .body(new OpenedTicket(
                            ticket.id(),
                            ticket.number(),
                            ticket.topic(),
                            ticket.status(),
                            ticket.sessionId(),
                            ticket.hostId(),
                            ticket.createdAt(),
                            ticket.updatedAt(),
                            ticket.dueAt(),
                            opened.emailComing()));
        };
        if (idempotencyKey == null) {
            return send.get();
        }
        // Keys are a user's own; a message from nobody signed in is scoped by the address it's answered at.
        var scope = userId != null
                ? userId
                : UUID.nameUUIDFromBytes(("support:" + request.replyTo().strip().toLowerCase(Locale.ROOT))
                        .getBytes(StandardCharsets.UTF_8));
        return idempotent.execute(
                "support.idempotency_keys",
                scope,
                idempotencyKey,
                new Attempt(
                        request.topic(),
                        request.message(),
                        request.replyTo(),
                        request.sessionId(),
                        request.hostId(),
                        request.subject(),
                        request.name(),
                        request.organisation(),
                        request.attachments(),
                        request.bug()),
                send);
    }

    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/v1/support/tickets")
    SupportTickets mine(@AuthenticationPrincipal CurrentUser user) {
        return new SupportTickets(
                tickets.mine(user.id()).stream().map(this::shown).toList());
    }

    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/v1/support/tickets/{id}")
    SupportThread thread(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        var ticket = tickets.own(user.id(), id);
        return thread(ticket);
    }

    /** The person adds to their own ticket, which is open again. */
    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/v1/support/tickets/{id}/messages")
    SupportThread reply(
            @AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @Valid @RequestBody Reply request) {
        return thread(tickets.reply(
                user.id(), id, request.message(), request.attachments() == null ? List.of() : request.attachments()));
    }

    /** A link that downloads one file of the person's own ticket; never shown in the browser. */
    @OpenToWaitingUsers
    @OpenToHeldAccounts
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/v1/support/tickets/{id}/attachments/{attachment}")
    SupportFileLink attachment(
            @AuthenticationPrincipal CurrentUser user, @PathVariable UUID id, @PathVariable UUID attachment) {
        var link = attachments.link(tickets.own(user.id(), id).id(), attachment);
        return new SupportFileLink(link.url(), link.expiresAt());
    }

    private SupportTicket shown(Tickets.StoredTicket ticket) {
        return SupportTicket.of(
                ticket,
                ticket.topic().equals("bug") ? bugs.progress(ticket.id()).orElse(null) : null);
    }

    private SupportThread thread(Tickets.StoredTicket ticket) {
        var files = attachments.of(ticket.id());
        return new SupportThread(
                shown(ticket),
                tickets.messages(ticket.id()).stream()
                        .map(message -> new SupportMessage(
                                message.author(),
                                message.body(),
                                message.createdAt(),
                                files.stream()
                                        .filter(file -> file.messageId().equals(message.id()))
                                        .map(file -> new SupportAttachment(
                                                file.id(), file.kind(), file.name(), file.sizeBytes()))
                                        .toList()))
                        .toList());
    }

    record Topic(String code, String label) {}

    record GrievanceOfficer(String name, String email, String postalAddress) {}

    /** What the Contact and Privacy pages show: the topics, the grievance officer, and how soon we answer. */
    record PublicContact(List<Topic> topics, GrievanceOfficer grievanceOfficer, long responseDays) {}

    @GetMapping("/v1/public/contact")
    ResponseEntity<PublicContact> contact() {
        var grievance = legal.grievance();
        return ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofMinutes(10))
                        .cachePublic())
                .body(new PublicContact(
                        Tickets.TOPICS.entrySet().stream()
                                .map(topic -> new Topic(topic.getKey(), topic.getValue()))
                                .toList(),
                        new GrievanceOfficer(grievance.name(), grievance.email(), grievance.postalAddress()),
                        legal.support().responseDue().toDays()));
    }
}
