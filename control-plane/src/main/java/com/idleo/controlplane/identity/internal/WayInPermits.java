package com.idleo.controlplane.identity.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Leave to remove or change one way in (ADR 0068), for five minutes after a fresh sign-in or a passkey asked for it.
 * The provider does the removal; when the next token shows it, a permit means the person asked, so only their other
 * devices sign in again. Without one, nobody here asked, so every sign-in ends, this one too.
 */
@Component
class WayInPermits {

    static final Duration LIFE = Duration.ofMinutes(5);

    private final JdbcClient jdbc;
    private final Clock clock;

    WayInPermits(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    void grant(UUID userId, WaysIn.Way way) {
        jdbc.sql("""
                        insert into identity.way_in_permits (user_id, way, until) values (:user, :way, :until)
                        on conflict (user_id, way) do update set until = excluded.until
                        """)
                .param("user", userId)
                .param("way", way.code())
                .param("until", Timestamp.from(Instant.now(clock).plus(LIFE)))
                .update();
    }

    /** Uses up the permit: whether there was a live one. */
    boolean spend(UUID userId, WaysIn.Way way) {
        return jdbc.sql("delete from identity.way_in_permits where user_id = :user and way = :way and until > :now")
                        .param("user", userId)
                        .param("way", way.code())
                        .param("now", Timestamp.from(Instant.now(clock)))
                        .update()
                == 1;
    }
}
