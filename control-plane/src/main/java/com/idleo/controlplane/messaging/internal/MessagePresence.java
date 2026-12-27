package com.idleo.controlplane.messaging.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Who is typing and who is here (ADR 0082). All of it lives only in Valkey, with an expiry: never in PostgreSQL, never
 * in a log. With Valkey down nothing is shown, and nothing else changes.
 */
@Component
class MessagePresence {

    /** Typing is forgotten after this long without another word of it. */
    static final Duration TYPING = Duration.ofSeconds(6);

    /** Online: an app of theirs has a stream open and was used this recently. */
    static final Duration USED_WITHIN = Duration.ofMinutes(2);

    private static final Duration STREAM_SEEN_FOR = Duration.ofSeconds(10);
    private static final Duration USE_KEPT_FOR = Duration.ofHours(25);

    private static final Logger log = LoggerFactory.getLogger(MessagePresence.class);

    private final StringRedisTemplate redis;
    private final Clock clock;

    MessagePresence(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** The other side of {@code thread} is typing to {@code reader}. */
    void typing(UUID reader, UUID thread) {
        quietly(() -> {
            var key = typingKey(reader);
            redis.opsForZSet().add(key, thread.toString(), (double)
                    clock.instant().plus(TYPING).toEpochMilli());
            redis.expire(key, TYPING.plusSeconds(2));
        });
    }

    void stoppedTyping(UUID reader, UUID thread) {
        quietly(() -> redis.opsForZSet().remove(typingKey(reader), thread.toString()));
    }

    /** The threads someone is typing to {@code reader} in, with how many milliseconds each stays unless said again. */
    Map<UUID, Long> typingTo(UUID reader) {
        var found = new LinkedHashMap<UUID, Long>();
        quietly(() -> {
            var now = clock.instant().toEpochMilli();
            var rows = redis.opsForZSet().rangeByScoreWithScores(typingKey(reader), (double) now + 1, Double.MAX_VALUE);
            if (rows != null) {
                for (var row : rows) {
                    var thread = row.getValue();
                    var until = row.getScore();
                    if (thread != null && until != null) {
                        found.put(UUID.fromString(thread), until.longValue() - now);
                    }
                }
            }
        });
        return found;
    }

    /** An app of theirs has a stream open. */
    void streaming(UUID user) {
        quietly(() -> redis.opsForValue().set("messaging:stream:" + user, "1", STREAM_SEEN_FOR));
    }

    /** They used an app just now. */
    void used(UUID user) {
        quietly(() -> redis.opsForValue()
                .set("messaging:used:" + user, Long.toString(clock.instant().toEpochMilli()), USE_KEPT_FOR));
    }

    /** Forgets when they were last here: they turned "Show when I'm online" off. */
    void forget(UUID user) {
        quietly(() -> redis.delete("messaging:used:" + user));
    }

    /**
     * {@code online}, {@code today} (used on the reader's day) or null. Never a time: that would tell a stranger when
     * someone's home is empty.
     */
    @Nullable
    String of(UUID user, ZoneId readersZone) {
        var found = new String[1];
        quietly(() -> {
            var used = redis.opsForValue().get("messaging:used:" + user);
            if (used == null) {
                return;
            }
            var at = Instant.ofEpochMilli(Long.parseLong(used));
            var now = clock.instant();
            if (at.isAfter(now.minus(USED_WITHIN)) && Boolean.TRUE.equals(redis.hasKey("messaging:stream:" + user))) {
                found[0] = "online";
            } else if (LocalDate.ofInstant(at, readersZone).equals(LocalDate.ofInstant(now, readersZone))) {
                found[0] = "today";
            }
        });
        return found[0];
    }

    private static String typingKey(UUID reader) {
        return "messaging:typing:" + reader;
    }

    private static void quietly(Runnable work) {
        try {
            work.run();
        } catch (DataAccessException | IllegalStateException valkeyDown) {
            // The second is a connection already closed as this instance stops, a stream's last turn still running.
            log.debug("Typing and presence skipped: Valkey can't be reached ({})", valkeyDown.getMessage());
        }
    }
}
