package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** The idempotency-keys retention rule (ADR 0037): a key is kept until it expires, whatever became of its request. */
@ControlPlaneTest
class IdempotencyKeysRetentionTests {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    RetentionJobs retention;

    @Test
    void aKeyWhoseRequestNeverFinishedIsDeletedOnceItExpires() {
        // A request whose instance died before it answered leaves its key in progress: the account and the request's
        // hash
        // stay with it, and nothing but this rule deletes them.
        var user = UUID.randomUUID();
        var now = clock.instant();
        for (var state : new String[] {"in_progress", "completed"}) {
            jdbc.update(
                    """
                    insert into messaging.idempotency_keys
                        (user_id, idempotency_key, request_hash, state, locked_at, created_at, expires_at)
                    values (?, ?, '\\x00', ?, ?, ?, ?)
                    """,
                    user,
                    state,
                    state,
                    Timestamp.from(now.minus(Duration.ofDays(2))),
                    Timestamp.from(now.minus(Duration.ofDays(2))),
                    Timestamp.from(now.minus(Duration.ofDays(1))));
        }

        retention.run(retention.rules().get("idempotency-keys"));

        assertThat(jdbc.queryForObject(
                        "select count(*) from messaging.idempotency_keys where user_id = ?", Integer.class, user))
                .isZero();
    }
}
