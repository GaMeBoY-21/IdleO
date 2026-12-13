package com.idleo.controlplane.identity.internal;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Whether a signed-in account has a username (ADR 0077), asked of every request {@link AccessRules} checks. An account
 * keeps a name once it has one, unless Trust & Safety resets it, so a yes is remembered here for a minute: a reset on
 * another instance reaches this one within that. A no is never remembered.
 */
@Component
class UsernameGate {

    private static final Duration REMEMBERED = Duration.ofMinutes(1);

    /** Past this many, the memory starts again: it only saves a lookup by primary key. */
    private static final int MOST = 100_000;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, Long> named = new ConcurrentHashMap<>();

    UsernameGate(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    boolean hasName(UUID user) {
        var now = clock.millis();
        var until = named.get(user);
        if (until != null && until > now) {
            return true;
        }
        var has = jdbc.sql("select username is not null from identity.users where id = :id")
                .param("id", user)
                .query(Boolean.class)
                .optional()
                .orElse(false);
        if (has) {
            remember(user, now);
        } else {
            named.remove(user);
        }
        return has;
    }

    void knowsNameOf(UUID user) {
        remember(user, clock.millis());
    }

    void forget(UUID user) {
        named.remove(user);
    }

    private void remember(UUID user, long now) {
        if (named.size() >= MOST) {
            named.clear();
        }
        named.put(user, now + REMEMBERED.toMillis());
    }
}
