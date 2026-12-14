package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.io.IOException;
import java.time.Duration;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Each person's live view of their messages (ADR 0078), as Server-Sent Events: {@code messages} with the unread count,
 * on connect and whenever anything in their threads changes. The app reads what changed itself. A send, a read or a block
 * on this instance is a hint that wakes the streams of the two people at once; every stream also looks on its own timer,
 * which covers the other instances and anything an admin did. A stream closes after a while, so the client reconnects
 * with a fresh token.
 */
@Component
@EnableConfigurationProperties(MessageStreams.Properties.class)
class MessageStreams implements DisposableBean {

    /**
     * @param rereadEvery how often an open stream looks for a change without a hint
     * @param keepAliveEvery how often a quiet stream sends a comment
     * @param maxOpen how long a stream stays open
     * @param maxPerPerson the most streams one person may have open on one instance
     */
    @ConfigurationProperties("messaging.streams")
    @Validated
    record Properties(
            @NotNull Duration rereadEvery,
            @NotNull Duration keepAliveEvery,
            @NotNull Duration maxOpen,
            @Positive int maxPerPerson) {}

    /** The {@code messages} event. */
    @io.swagger.v3.oas.annotations.media.Schema(name = "MessagesEvent")
    record MessagesEvent(int unread) {}

    private final class Stream {
        final UUID user;
        final SseEmitter emitter;
        final long opened = System.nanoTime();
        volatile long lastSent = System.nanoTime();
        volatile String seen = "";

        Stream(UUID user, SseEmitter emitter) {
            this.user = user;
            this.emitter = emitter;
        }

        /** Sends the count when anything in the person's threads changed. */
        void look() {
            try {
                var unread = conversations.unreadTotal(user);
                var now = fingerprint(user) + "|" + unread;
                if (!now.equals(seen)) {
                    seen = now;
                    emitter.send(SseEmitter.event()
                            .name("messages")
                            .data(new MessagesEvent(unread), MediaType.APPLICATION_JSON));
                    lastSent = System.nanoTime();
                }
            } catch (IOException | IllegalStateException gone) {
                close();
            } catch (RuntimeException failed) {
                // A database blip: the next turn tries again.
            }
        }

        void tick() {
            if (System.nanoTime() - opened > properties.maxOpen().toNanos()) {
                emitter.complete();
                close();
                return;
            }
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
    private final JdbcClient jdbc;
    private final Properties properties;
    private final Set<Stream> open = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        var thread = new Thread(runnable, "message-streams");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService work = Executors.newVirtualThreadPerTaskExecutor();

    MessageStreams(Conversations conversations, JdbcClient jdbc, Properties properties) {
        this.conversations = conversations;
        this.jdbc = jdbc;
        this.properties = properties;
        var every = properties.rereadEvery().toMillis();
        timer.scheduleWithFixedDelay(this::tick, every, every, TimeUnit.MILLISECONDS);
    }

    /** Opens a stream for {@code user}; 429 {@code too-many-streams} past the most a person may have here. */
    SseEmitter open(UUID user) {
        var theirs = open.stream().filter(stream -> stream.user.equals(user)).count();
        if (theirs >= properties.maxPerPerson()) {
            throw ApiProblem.of(Problem.TOO_MANY_STREAMS, "Close another IdleO tab, then try again.");
        }
        var emitter = new SseEmitter(properties.maxOpen().toMillis() + 5_000);
        var stream = new Stream(user, emitter);
        emitter.onCompletion(stream::close);
        emitter.onTimeout(stream::close);
        emitter.onError(failure -> stream.close());
        open.add(stream);
        work.execute(stream::look);
        return emitter;
    }

    /** Wakes these people's streams on this instance at once. */
    void changed(Collection<UUID> users) {
        for (var stream : open) {
            if (users.contains(stream.user)) {
                work.execute(stream::look);
            }
        }
    }

    private void tick() {
        for (var stream : open) {
            work.execute(stream::tick);
        }
    }

    /**
     * What the person's threads look like now, cheaply: their newest activity, the threads' versions (a message hidden,
     * a rename), their unread count and the blocks. A change in any is a reason to tell them.
     */
    private String fingerprint(UUID user) {
        return jdbc.sql("""
                        select coalesce(max(t.active_at)::text, '') || '|' || coalesce(sum(t.version), 0) || '|'
                               || (select count(*) from messaging.blocks b join messaging.threads u on u.id = b.thread_id
                                   where u.renter_id = :user or u.host_id = :user)
                        from messaging.threads t where t.renter_id = :user or t.host_id = :user""").param("user", user).query(String.class).single();
    }

    @Override
    public void destroy() {
        timer.shutdownNow();
        work.shutdownNow();
        open.forEach(stream -> stream.emitter.complete());
    }
}
