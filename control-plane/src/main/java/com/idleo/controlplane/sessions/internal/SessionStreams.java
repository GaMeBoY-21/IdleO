package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CallingKeys;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * One live stream per session (ADR 0019): the web app, the CLI and the SDK all follow a session
 * through it, as Server-Sent Events.
 *
 * <ul>
 *   <li>{@code session}: the whole session, built by the same view as {@code GET /v1/sessions/{id}}; sent on
 *       connect, then whenever it changes.
 *   <li>{@code logs}: an attempt and its newest log chunk, whenever a new one exists.
 *   <li>A comment every so often keeps proxies from closing a quiet stream.
 * </ul>
 *
 * It closes after the last {@code session} event once the session is settled, and after a while in any case, so the
 * client reconnects with a fresh token. Changes arrive as hints ({@link SessionHints}); each stream also re-reads on
 * its own timer and sends only what differs, which covers the per-minute accrual, a lost hint and Valkey being down.
 * A renter has at most a few streams open, on every instance together ({@link OpenStreamCounts}).
 */
@Component
@EnableConfigurationProperties(SessionStreams.Properties.class)
class SessionStreams implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SessionStreams.class);

    /**
     * @param maxPerRenter the most streams one renter may have open at once, whichever instances hold them
     * @param rereadEvery how often an open stream re-reads its session without a hint
     * @param keepAliveEvery how often a quiet stream sends a comment
     * @param maxOpen how long a stream stays open before it closes and the client reconnects
     * @param keyCheckEvery how often a stream opened with an API key makes sure the key still works, and ends if it doesn't
     */
    @ConfigurationProperties("sessions.streams")
    @Validated
    record Properties(
            int maxPerRenter,
            @NotNull Duration rereadEvery,
            @NotNull Duration keepAliveEvery,
            @NotNull Duration maxOpen,
            @NotNull Duration keyCheckEvery) {}

    /** The {@code logs} event: an attempt's newest chunk, for {@code GET /v1/sessions/{id}/logs}. */
    @io.swagger.v3.oas.annotations.media.Schema(name = "SessionLogsEvent")
    record LogsEvent(int attempt, int latestSeq) {}

    private final SessionStore store;
    private final SessionViews views;
    private final SessionLogs logs;
    private final OpenStreamCounts counts;
    private final Properties properties;
    private final JsonMapper json;
    private final CallingKeys keys;
    private final Set<Stream> open = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
        var thread = new Thread(runnable, "session-streams");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService work = Executors.newVirtualThreadPerTaskExecutor();

    SessionStreams(
            SessionStore store,
            SessionViews views,
            SessionLogs logs,
            SessionHints hints,
            OpenStreamCounts counts,
            Properties properties,
            JsonMapper json,
            CallingKeys keys) {
        this.keys = keys;
        this.store = store;
        this.views = views;
        this.logs = logs;
        this.counts = counts;
        this.properties = properties;
        this.json = json;
        hints.listen(this::wake);
        timer.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
        timer.scheduleWithFixedDelay(
                () -> work.execute(() ->
                        counts.renew(open.stream().map(stream -> stream.counted).toList())),
                OpenStreamCounts.RENEW_EVERY.toSeconds(),
                OpenStreamCounts.RENEW_EVERY.toSeconds(),
                TimeUnit.SECONDS);
    }

    /** One open stream. Sends are serialised per stream. */
    private final class Stream {
        final UUID renterId;
        /** How it counts towards the renter's most, across instances. */
        final OpenStreamCounts.Counted counted;

        final UUID sessionId;
        /** The API key it was opened with; null for a browser's sign-in. */
        final @Nullable UUID keyId;

        final SseEmitter emitter;
        /** System.nanoTime() readings: these are timers, not times anything is billed or shown by. */
        final long openedAt;

        volatile long readAt;
        volatile long sentAt;
        volatile long keyCheckedAt;
        String lastSession = "";
        final Map<Integer, Integer> lastLogs = new HashMap<>();
        boolean closed;

        Stream(OpenStreamCounts.Counted counted, UUID sessionId, @Nullable UUID keyId, SseEmitter emitter, long now) {
            this.keyId = keyId;
            this.keyCheckedAt = now;
            this.renterId = counted.renterId();
            this.counted = counted;
            this.sessionId = sessionId;
            this.emitter = emitter;
            this.openedAt = now;
            this.readAt = now;
            this.sentAt = now;
        }

        /** Reads the session and sends what changed; closes once it's settled. */
        synchronized void refresh() {
            if (closed) {
                return;
            }
            var now = System.nanoTime();
            readAt = now;
            try {
                var session = store.find(sessionId).orElseThrow();
                var view = views.of(session);
                var body = json.writeValueAsString(view);
                if (!body.equals(lastSession)) {
                    emitter.send(SseEmitter.event().name("session").data(body, MediaType.APPLICATION_JSON));
                    lastSession = body;
                    sentAt = now;
                }
                for (var progress : logs.progress(sessionId)) {
                    if (lastLogs.getOrDefault(progress.attempt(), 0) < progress.latestSeq()) {
                        emitter.send(SseEmitter.event()
                                .name("logs")
                                .data(
                                        json.writeValueAsString(
                                                new LogsEvent(progress.attempt(), progress.latestSeq())),
                                        MediaType.APPLICATION_JSON));
                        lastLogs.put(progress.attempt(), progress.latestSeq());
                        sentAt = now;
                    }
                }
                if (view.settled()) {
                    close();
                }
            } catch (IOException | IllegalStateException gone) {
                // The client went away, or the emitter has already completed.
                drop();
            } catch (RuntimeException e) {
                log.warn("Couldn't refresh the stream of session {}; it tries again shortly", sessionId, e);
            }
        }

        /** Ends the stream once the key it was opened with is revoked, past its end date, or its owner's account is held. */
        void checkKey() {
            keyCheckedAt = System.nanoTime();
            try {
                if (keyId != null && !keys.alive(keyId)) {
                    close();
                }
            } catch (RuntimeException e) {
                log.warn("Couldn't check the API key of a stream; it tries again shortly", e);
            }
        }

        synchronized void keepAlive() {
            if (closed) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().comment("keep-alive"));
                sentAt = System.nanoTime();
            } catch (IOException | IllegalStateException gone) {
                drop();
            }
        }

        synchronized void close() {
            if (!closed) {
                closed = true;
                forget();
                emitter.complete();
            }
        }

        synchronized void drop() {
            closed = true;
            forget();
        }

        private void forget() {
            if (open.remove(this)) {
                work.execute(() -> counts.close(counted));
            }
        }
    }

    /**
     * Opens a stream of the renter's session; {@code too-many-streams} if they already have the most open. The caller
     * has checked the session is theirs and their account is active. One opened with an API key ends soon after the key
     * stops working.
     */
    SseEmitter open(UUID renterId, UUID sessionId, @Nullable UUID keyId) {
        // Only a name for the count: never stored, so not a UUIDv7 from the generator.
        var counted = new OpenStreamCounts.Counted(renterId, UUID.randomUUID());
        long theirs = switch (counts.open(counted, properties.maxPerRenter())) {
            case OpenStreamCounts.Answer.Added _ -> 0;
            case OpenStreamCounts.Answer.Full full -> full.open();
            case OpenStreamCounts.Answer.Unknown _ ->
                open.stream().filter(stream -> stream.renterId.equals(renterId)).count();
        };
        if (theirs >= properties.maxPerRenter()) {
            throw ApiProblem.of(
                    Problem.TOO_MANY_STREAMS,
                    "You have " + theirs + " event streams open, the most at once; close one first.");
        }
        // A little longer than the stream lasts, so it's always closed here, never by the container's timeout.
        var emitter = new SseEmitter(properties.maxOpen().plusMinutes(1).toMillis());
        var stream = new Stream(counted, sessionId, keyId, emitter, System.nanoTime());
        emitter.onCompletion(stream::drop);
        emitter.onTimeout(stream::close);
        emitter.onError(error -> stream.drop());
        open.add(stream);
        work.execute(stream::refresh);
        return emitter;
    }

    /** A hint: refresh this instance's streams of the session now. */
    private void wake(UUID sessionId) {
        for (var stream : open) {
            if (stream.sessionId.equals(sessionId)) {
                work.execute(stream::refresh);
            }
        }
    }

    private void tick() {
        try {
            var now = System.nanoTime();
            for (var stream : open) {
                if (stream.keyId != null
                        && now - stream.keyCheckedAt
                                >= properties.keyCheckEvery().toNanos()) {
                    work.execute(stream::checkKey);
                }
                if (now - stream.openedAt >= properties.maxOpen().toNanos()) {
                    work.execute(stream::close);
                } else if (now - stream.readAt >= properties.rereadEvery().toNanos()) {
                    work.execute(stream::refresh);
                } else if (now - stream.sentAt >= properties.keepAliveEvery().toNanos()) {
                    work.execute(stream::keepAlive);
                }
            }
        } catch (RuntimeException e) {
            log.warn("The stream timer failed; it runs again in a second", e);
        }
    }

    /** How many streams are open on this instance. */
    int openCount() {
        return open.size();
    }

    @Override
    public void destroy() {
        timer.shutdownNow();
        // The streams close, and stop counting at once: their clients open them again on another instance.
        open.forEach(Stream::close);
        work.shutdown();
        try {
            if (!work.awaitTermination(2, TimeUnit.SECONDS)) {
                work.shutdownNow();
            }
        } catch (InterruptedException e) {
            work.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
