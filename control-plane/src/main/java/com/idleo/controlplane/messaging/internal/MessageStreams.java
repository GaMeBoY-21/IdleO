package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.ValkeyHints;
import com.idleo.controlplane.identity.CallingKeys;
import com.idleo.controlplane.identity.Usernames;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Each person's live view of their messages (ADR 0078), as Server-Sent Events: {@code messages} with the unread count and
 * what an app of theirs hasn't said it has, on connect and whenever anything in their threads changes; and {@code
 * typing} with who is typing to them (ADR 0082). The app reads what changed itself. A send, a read or a block is a hint
 * that wakes the streams of the two people at once, on every instance ({@link MessageHints}); every stream also looks on
 * its own timer, which covers a lost hint and anything an admin did. A stream closes after a while, so the client
 * reconnects with a fresh token.
 */
@Component
@EnableConfigurationProperties(MessageStreams.Properties.class)
class MessageStreams implements DisposableBean {

    /**
     * @param rereadEvery how often an open stream looks for a change without a hint
     * @param keepAliveEvery how often a quiet stream sends a comment
     * @param maxOpen how long a stream stays open
     * @param maxPerPerson the most streams one person may have open on one instance
     * @param keyCheckEvery how often a stream opened with an API key makes sure the key still works, and ends if it doesn't
     */
    @ConfigurationProperties("messaging.streams")
    @Validated
    record Properties(
            @NotNull Duration rereadEvery,
            @NotNull Duration keepAliveEvery,
            @NotNull Duration maxOpen,
            @Positive int maxPerPerson,
            @NotNull Duration keyCheckEvery) {}

    /**
     * A message no app of the person's has said it has: acknowledge it with {@code POST /v1/messages/delivered}.
     *
     * @param upTo the newest message of the other side in the thread
     * @param from the other side's username, for a notification; null when their account was deleted
     * @param muted whether the person muted the conversation: no notification and no sound
     */
    record ArrivedMessage(
            UUID threadId, UUID upTo, @Nullable String from, boolean muted) {}

    /** The {@code messages} event. */
    @io.swagger.v3.oas.annotations.media.Schema(name = "MessagesEvent")
    record MessagesEvent(int unread, List<ArrivedMessage> arrived) {}

    /** Someone typing: forgotten after {@code forMillis} unless said again. */
    record TypingThread(UUID threadId, long forMillis) {}

    /** The {@code typing} event: every conversation someone is typing in now. */
    record TypingEvent(List<TypingThread> threads) {}

    private final class Stream {
        final UUID user;
        /** The API key it was opened with; null for a browser's sign-in. */
        final @Nullable UUID keyId;

        final SseEmitter emitter;
        final long opened = System.nanoTime();
        volatile long keyChecked = System.nanoTime();
        volatile long lastSent = System.nanoTime();
        volatile String seen = "";
        volatile String typed = "";

        Stream(UUID user, @Nullable UUID keyId, SseEmitter emitter) {
            this.user = user;
            this.keyId = keyId;
            this.emitter = emitter;
        }

        /** Sends the count when anything in the person's threads changed, and who is typing when that did. */
        void look() {
            try {
                var unread = conversations.unreadTotal(user);
                var now = fingerprint(user) + "|" + unread;
                if (!now.equals(seen)) {
                    seen = now;
                    send("messages", new MessagesEvent(unread, arrived(user)));
                }
                var typing = presence.typingTo(user);
                var who = typing.isEmpty()
                        ? ""
                        : typing.entrySet().stream()
                                .map(one ->
                                        one.getKey() + ":" + (clock.instant().toEpochMilli() + one.getValue()) / 100)
                                .collect(Collectors.joining(","));
                if (!who.equals(typed)) {
                    typed = who;
                    send(
                            "typing",
                            new TypingEvent(typing.entrySet().stream()
                                    .map(one -> new TypingThread(one.getKey(), one.getValue()))
                                    .toList()));
                }
            } catch (IOException | IllegalStateException gone) {
                close();
            } catch (RuntimeException failed) {
                // A database blip: the next turn tries again.
            }
        }

        private void send(String name, Object data) throws IOException {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
            lastSent = System.nanoTime();
        }

        void tick() {
            if (System.nanoTime() - opened > properties.maxOpen().toNanos()) {
                emitter.complete();
                close();
                return;
            }
            if (keyId != null
                    && System.nanoTime() - keyChecked
                            > properties.keyCheckEvery().toNanos()) {
                keyChecked = System.nanoTime();
                if (!keys.alive(keyId)) {
                    emitter.complete();
                    close();
                    return;
                }
            }
            presence.streaming(user);
            look();
            if (System.nanoTime() - lastSent > properties.keepAliveEvery().toNanos()) {
                try {
                    emitter.send(SseEmitter.event().comment("keep-alive"));
                    lastSent = System.nanoTime();
                } catch (IOException | IllegalStateException gone) {
                    close();
                }
            }
        }

        void close() {
            open.remove(this);
        }
    }

    private final Conversations conversations;
    private final Receipts receipts;
    private final MessagePresence presence;
    private final MessageHints hints;
    private final Usernames usernames;
    private final Clock clock;
    private final JdbcClient jdbc;
    private final Properties properties;
    private final CallingKeys keys;
    private final Set<Stream> open = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        var thread = new Thread(runnable, "message-streams");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService work = Executors.newVirtualThreadPerTaskExecutor();

    MessageStreams(
            Conversations conversations,
            Receipts receipts,
            MessagePresence presence,
            MessageHints hints,
            Usernames usernames,
            Clock clock,
            JdbcClient jdbc,
            Properties properties,
            CallingKeys keys) {
        this.keys = keys;
        this.conversations = conversations;
        this.receipts = receipts;
        this.presence = presence;
        this.hints = hints;
        this.usernames = usernames;
        this.clock = clock;
        this.jdbc = jdbc;
        this.properties = properties;
        var every = properties.rereadEvery().toMillis();
        timer.scheduleWithFixedDelay(this::tick, every, every, TimeUnit.MILLISECONDS);
        hints.listen(this::wake);
    }

    /** Opens a stream for {@code user}; 429 {@code too-many-streams} past the most a person may have here. */
    SseEmitter open(UUID user, @Nullable UUID keyId) {
        var theirs = open.stream().filter(stream -> stream.user.equals(user)).count();
        if (theirs >= properties.maxPerPerson()) {
            throw ApiProblem.of(Problem.TOO_MANY_STREAMS, "Close another IdleO tab, then try again.");
        }
        var emitter = new SseEmitter(properties.maxOpen().toMillis() + 5_000);
        var stream = new Stream(user, keyId, emitter);
        emitter.onCompletion(stream::close);
        emitter.onTimeout(stream::close);
        emitter.onError(failure -> stream.close());
        open.add(stream);
        presence.streaming(user);
        work.execute(stream::look);
        return emitter;
    }

    /** Once the change is committed, wakes these people's streams at once, here and on the other instances. */
    void changed(Collection<UUID> users) {
        ValkeyHints.afterCommit(() -> {
            wake(users);
            hints.publish(users);
        });
    }

    private void wake(Collection<UUID> users) {
        for (var stream : open) {
            if (users.contains(stream.user)) {
                work.execute(stream::look);
            }
        }
    }

    private List<ArrivedMessage> arrived(UUID user) {
        var waiting = receipts.arrivals(user, clock.instant());
        if (waiting.isEmpty()) {
            return List.of();
        }
        var names = usernames.shown(waiting.stream().map(Receipts.Arrival::from).toList());
        return waiting.stream()
                .map(one -> {
                    var from = names.get(one.from());
                    return new ArrivedMessage(
                            one.threadId(),
                            one.upTo(),
                            from == null || from.deleted() ? null : from.username(),
                            one.muted());
                })
                .toList();
    }

    private void tick() {
        for (var stream : open) {
            work.execute(stream::tick);
        }
    }

    /**
     * What the person's threads look like now, cheaply: their newest activity, the threads' versions (a message hidden,
     * edited or reacted to, a tick moved, a rename), the blocks, and how they themselves keep them. A change in any, or
     * in the unread count, is a reason to tell them.
     */
    private String fingerprint(UUID user) {
        return jdbc.sql("""
                        select coalesce(max(t.active_at)::text, '') || '|' || coalesce(sum(t.version), 0) || '|'
                               || (select count(*) from messaging.blocks b join messaging.threads u on u.id = b.thread_id
                                   where u.renter_id = :user or u.host_id = :user) || '|'
                               || (select coalesce(max(k.updated_at)::text, '') from messaging.thread_settings k
                                   join messaging.threads u on u.id = k.thread_id
                                   where (u.renter_id = :user and k.side = 'renter')
                                      or (u.host_id = :user and k.side = 'host')) || '|'
                               || (select count(*) from messaging.removals g
                                   join messaging.threads u on u.id = g.thread_id
                                   where (u.renter_id = :user and g.side = 'renter')
                                      or (u.host_id = :user and g.side = 'host')) || '|'
                               || (select count(*) from messaging.thread_settings k
                                   join messaging.threads u on u.id = k.thread_id
                                   where k.muted_until > :now and ((u.renter_id = :user and k.side = 'renter')
                                      or (u.host_id = :user and k.side = 'host')))
                        from messaging.threads t where t.renter_id = :user or t.host_id = :user""")
                .param("user", user)
                .param("now", Timestamp.from(clock.instant()))
                .query(String.class)
                .single();
    }

    @Override
    public void destroy() {
        timer.shutdownNow();
        work.shutdownNow();
        open.forEach(stream -> stream.emitter.complete());
    }
}
