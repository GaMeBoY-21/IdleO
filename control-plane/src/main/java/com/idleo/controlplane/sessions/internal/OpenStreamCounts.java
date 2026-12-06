package com.idleo.controlplane.sessions.internal;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * How many event streams each renter has open on every instance together (ADR 0019), in Valkey: a sorted set for each
 * renter, one member a stream, scored by when it stops counting. The instance holding a stream renews it every {@link
 * #RENEW_EVERY} and removes it when it closes, so an instance that dies takes its streams with it within {@link #LIFETIME}.
 * The times are Valkey's own clock, the one clock the instances share.
 *
 * <p>Valkey is never required: when it can't answer, {@link #open} says so and the caller counts its own streams, so the
 * cap is then each instance's, as it was before the count was shared.
 */
@Component
class OpenStreamCounts {

    static final String KEY_PREFIX = "sessions:streams:";
    static final Duration RENEW_EVERY = Duration.ofSeconds(15);
    static final Duration LIFETIME = Duration.ofSeconds(50);

    /** Adds the stream if fewer than the most are open: -1 when added, else how many are. */
    private static final RedisScript<Long> OPEN = RedisScript.of("""
            local time = redis.call('TIME')
            local now = time[1] * 1000 + math.floor(time[2] / 1000)
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now)
            local open = redis.call('ZCARD', KEYS[1])
            if open >= tonumber(ARGV[2]) then
              return open
            end
            redis.call('ZADD', KEYS[1], now + ARGV[3], ARGV[1])
            redis.call('PEXPIRE', KEYS[1], ARGV[3])
            return -1
            """, Long.class);

    /** Counts the stream for another lifetime, adding it back if Valkey lost it. */
    private static final String RENEW = """
            local time = redis.call('TIME')
            redis.call('ZADD', KEYS[1], time[1] * 1000 + math.floor(time[2] / 1000) + ARGV[2], ARGV[1])
            return redis.call('PEXPIRE', KEYS[1], ARGV[2])
            """;

    private static final Logger log = LoggerFactory.getLogger(OpenStreamCounts.class);

    private final StringRedisTemplate redis;

    OpenStreamCounts(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** One open stream. */
    record Counted(UUID renterId, UUID streamId) {}

    /** The answer to {@link #open}. */
    sealed interface Answer {
        /** It counts from now. */
        record Added() implements Answer {}

        /** The renter already has {@code open}, the most. */
        record Full(long open) implements Answer {}

        /** Valkey can't say; count what's open here. */
        record Unknown() implements Answer {}
    }

    Answer open(Counted stream, int most) {
        try {
            var open = redis.execute(
                    OPEN,
                    List.of(KEY_PREFIX + stream.renterId()),
                    stream.streamId().toString(),
                    Integer.toString(most),
                    Long.toString(LIFETIME.toMillis()));
            return open == null ? new Answer.Unknown() : open < 0 ? new Answer.Added() : new Answer.Full(open);
        } catch (RuntimeException valkeyDown) {
            log.warn(
                    "Open streams are counted on this instance only: Valkey can't be reached ({})",
                    valkeyDown.toString());
            return new Answer.Unknown();
        }
    }

    /** Keeps these counted. If Valkey can't be reached they are again at the next turn. */
    void renew(Collection<Counted> streams) {
        if (streams.isEmpty()) {
            return;
        }
        try {
            var script = RENEW.getBytes(StandardCharsets.UTF_8);
            var lifetime = Long.toString(LIFETIME.toMillis()).getBytes(StandardCharsets.UTF_8);
            redis.executePipelined((RedisCallback<Object>) connection -> {
                for (var stream : streams) {
                    connection
                            .scriptingCommands()
                            .eval(
                                    script,
                                    org.springframework.data.redis.connection.ReturnType.INTEGER,
                                    1,
                                    (KEY_PREFIX + stream.renterId()).getBytes(StandardCharsets.UTF_8),
                                    stream.streamId().toString().getBytes(StandardCharsets.UTF_8),
                                    lifetime);
                }
                return null;
            });
        } catch (RuntimeException valkeyDown) {
            log.debug("Open streams not renewed in Valkey; the next turn does", valkeyDown);
        }
    }

    void close(Counted stream) {
        try {
            redis.opsForZSet()
                    .remove(KEY_PREFIX + stream.renterId(), stream.streamId().toString());
        } catch (RuntimeException valkeyDown) {
            log.debug("A closed stream stays counted for at most {}", LIFETIME, valkeyDown);
        }
    }
}
