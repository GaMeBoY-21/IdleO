package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.UserDirectory;
import jakarta.validation.constraints.Positive;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * How much one person may send (ADR 0078): in one thread a minute, across threads a minute, and in a day, each lower for
 * an account under a week old, which is where spam comes from. Counted from the messages themselves, under the sender's
 * lock, so the counts are exact; a message deleted for both still counts.
 */
@Component
@EnableConfigurationProperties(MessageLimits.Properties.class)
class MessageLimits {

    static final Duration NEW_ACCOUNT = Duration.ofDays(7);

    /**
     * @param perThreadPerMinute in one thread in a minute
     * @param perMinute across every thread in a minute
     * @param perDay across every thread in a day
     * @param newPerThreadPerMinute the same three for an account under a week old
     */
    @ConfigurationProperties("messaging.limits")
    @Validated
    record Properties(
            @Positive int perThreadPerMinute,
            @Positive int perMinute,
            @Positive int perDay,
            @Positive int newPerThreadPerMinute,
            @Positive int newPerMinute,
            @Positive int newPerDay) {}

    private final JdbcClient jdbc;
    private final UserDirectory users;
    private final Properties limits;

    MessageLimits(JdbcClient jdbc, UserDirectory users, Properties limits) {
        this.jdbc = jdbc;
        this.users = users;
        this.limits = limits;
    }

    /** Refuses with 429 and Retry-After when one more message would go over a limit. */
    void check(UUID sender, UUID thread, Instant now) {
        var young = users.createdAt(sender)
                .map(created -> created.isAfter(now.minus(NEW_ACCOUNT)))
                .orElse(true);
        var minute = now.minus(Duration.ofMinutes(1));
        if (count(sender, thread, minute) >= (young ? limits.newPerThreadPerMinute() : limits.perThreadPerMinute())
                || count(sender, null, minute) >= (young ? limits.newPerMinute() : limits.perMinute())) {
            throw refused("You're sending quickly. Wait a minute, then send it.", wait(sender, minute, now, 60));
        }
        var day = now.minus(Duration.ofDays(1));
        if (count(sender, null, day) >= (young ? limits.newPerDay() : limits.perDay())) {
            throw refused("You've sent today's most messages. Try again later.", wait(sender, day, now, 86_400));
        }
    }

    private long count(UUID sender, @org.jspecify.annotations.Nullable UUID thread, Instant since) {
        return jdbc.sql("""
                        select count(*) from messaging.messages
                        where sender_id = :sender and (kind = 'text' or deleted_at is not null) and created_at > :since
                          and (cast(:thread as uuid) is null or thread_id = :thread)""")
                .param("sender", sender)
                .param("since", Timestamp.from(since))
                .param("thread", thread)
                .query(Long.class)
                .single();
    }

    /** Seconds until the oldest message counted leaves the window. */
    private long wait(UUID sender, Instant since, Instant now, long window) {
        return jdbc.sql("""
                        select min(created_at) from messaging.messages
                        where sender_id = :sender and (kind = 'text' or deleted_at is not null) and created_at > :since""")
                .param("sender", sender)
                .param("since", Timestamp.from(since))
                .query(Timestamp.class)
                .optional()
                .map(oldest ->
                        Math.max(1, oldest.toInstant().plusSeconds(window).getEpochSecond() - now.getEpochSecond()))
                .orElse(window);
    }

    private static ApiProblem refused(String detail, long seconds) {
        return ApiProblem.of(Problem.TOO_MANY_MESSAGES, detail).retryAfter(Duration.ofSeconds(seconds));
    }
}
