package com.idleo.controlplane.messaging.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * A person's two settings (ADR 0082), both on until turned off and both working both ways: with seen ticks off they
 * neither show nor see them, and likewise whether they're online.
 */
@Component
class Preferences {

    record Choices(boolean seenTicks, boolean showOnline) {}

    private static final Choices DEFAULT = new Choices(true, true);

    private final JdbcClient jdbc;

    Preferences(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Choices of(UUID user) {
        return jdbc.sql("select seen_ticks, show_online from messaging.preferences where user_id = :user")
                .param("user", user)
                .query((rs, n) -> new Choices(rs.getBoolean("seen_ticks"), rs.getBoolean("show_online")))
                .optional()
                .orElse(DEFAULT);
    }

    boolean seenBetween(UUID one, UUID other) {
        return of(one).seenTicks() && of(other).seenTicks();
    }

    boolean onlineBetween(UUID one, UUID other) {
        return of(one).showOnline() && of(other).showOnline();
    }

    /** Saves them, and bumps the person's threads, so the other side's open screens drop or gain the ticks. */
    void save(UUID user, Choices choices, Instant now) {
        jdbc.sql("""
                        insert into messaging.preferences (user_id, seen_ticks, show_online, updated_at)
                        values (:user, :seen, :online, :now)
                        on conflict (user_id) do update
                        set seen_ticks = excluded.seen_ticks, show_online = excluded.show_online,
                            updated_at = excluded.updated_at""")
                .param("user", user)
                .param("seen", choices.seenTicks())
                .param("online", choices.showOnline())
                .param("now", Timestamp.from(now))
                .update();
        jdbc.sql("update messaging.threads set version = version + 1 where renter_id = :user or host_id = :user")
                .param("user", user)
                .update();
    }
}
