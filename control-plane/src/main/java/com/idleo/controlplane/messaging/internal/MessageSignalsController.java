package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What an app says about its person as it goes (ADR 0082): which messages it has received, that they're typing, that
 * they're using it, and the two settings that turn showing those off.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/v1/messages")
class MessageSignalsController {

    /** The newest message of the other side that the app was given, in one thread. */
    record DeliveredPosition(
            @NotNull UUID threadId, @NotNull UUID upTo) {}

    record MarkDeliveredRequest(@NotNull @Size(max = 100) List<@NotNull @Valid DeliveredPosition> positions) {}

    /** @param typing false when the box was emptied */
    record TypingRequest(boolean typing) {}

    /**
     * @param seenTicks show when messages are seen, and see it
     * @param showOnline show when online, and see it
     */
    record MessagePreferences(boolean seenTicks, boolean showOnline) {}

    private final Conversations conversations;
    private final Receipts receipts;
    private final MessagePresence presence;
    private final Preferences preferences;
    private final MessageStreams streams;
    private final Flags flags;
    private final Clock clock;
    private final TransactionTemplate transactions;

    MessageSignalsController(
            Conversations conversations,
            Receipts receipts,
            MessagePresence presence,
            Preferences preferences,
            MessageStreams streams,
            Flags flags,
            Clock clock,
            TransactionTemplate transactions) {
        this.conversations = conversations;
        this.receipts = receipts;
        this.presence = presence;
        this.preferences = preferences;
        this.streams = streams;
        this.flags = flags;
        this.clock = clock;
        this.transactions = transactions;
    }

    /** Says an app of the caller's has the other side's messages up to these: their two ticks. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/delivered")
    ResponseEntity<Void> delivered(
            @AuthenticationPrincipal CurrentUser user, @Valid @RequestBody MarkDeliveredRequest request) {
        var told = new HashSet<UUID>();
        transactions.executeWithoutResult(status -> {
            for (var position : request.positions()) {
                var mine = conversations
                        .find(position.threadId(), user.id())
                        .orElseThrow(MessageSignalsController::notFound);
                if (!receipts.isTheirs(mine, position.upTo())) {
                    throw ApiProblem.invalid("upTo", "That isn't one of their messages in this conversation.");
                }
                var blocked = !conversations.blocks(mine.id()).isEmpty();
                if (receipts.delivered(mine, position.upTo(), blocked, clock.instant())) {
                    conversations.changedQuietly(mine.id());
                    told.add(mine.other());
                    told.add(user.id());
                }
            }
        });
        if (!told.isEmpty()) {
            streams.changed(told);
        }
        return ResponseEntity.noContent().build();
    }

    /** The caller is typing here, or has emptied the box. Kept a few seconds, in Valkey only. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/threads/{id}/typing")
    ResponseEntity<Void> typing(
            @AuthenticationPrincipal CurrentUser user,
            @PathVariable UUID id,
            @Valid @RequestBody TypingRequest request) {
        flags.require(Flag.MESSAGES);
        var mine = conversations.find(id, user.id()).orElseThrow(MessageSignalsController::notFound);
        conversations.requireMayWrite(mine, user.id());
        if (request.typing()) {
            presence.typing(mine.other(), mine.id());
        } else {
            presence.stoppedTyping(mine.other(), mine.id());
        }
        streams.changed(Set.of(mine.other()));
        return ResponseEntity.noContent().build();
    }

    /** The caller used an app just now: "Online" to those they share a conversation with, unless they turned it off. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @PostMapping("/active")
    ResponseEntity<Void> active(@AuthenticationPrincipal CurrentUser user) {
        if (preferences.of(user.id()).showOnline()) {
            presence.used(user.id());
        }
        return ResponseEntity.noContent().build();
    }

    /** The caller's two message settings. */
    @NeedsKeyScope(KeyScope.MESSAGES)
    @GetMapping("/preferences")
    MessagePreferences preferences(@AuthenticationPrincipal CurrentUser user) {
        var choices = preferences.of(user.id());
        return new MessagePreferences(choices.seenTicks(), choices.showOnline());
    }

    @NeedsKeyScope(KeyScope.MESSAGES)
    @PutMapping("/preferences")
    MessagePreferences save(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody MessagePreferences request) {
        transactions.executeWithoutResult(status -> preferences.save(
                user.id(), new Preferences.Choices(request.seenTicks(), request.showOnline()), clock.instant()));
        if (!request.showOnline()) {
            presence.forget(user.id());
        }
        streams.changed(Set.of(user.id()));
        return request;
    }

    private static ApiProblem notFound() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's no such conversation.");
    }
}
