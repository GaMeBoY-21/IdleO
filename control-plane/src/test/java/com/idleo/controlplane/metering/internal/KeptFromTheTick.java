package com.idleo.controlplane.metering.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * A test's {@code metering.metered_sessions} rows for sessions only its fake knows, kept out of the context's own
 * metering tick, which knows only the real ones: given a turn, it would settle their windows as empty and close an
 * ended one uncharged, whenever its 200 ms came round. A row is inserted with {@code turn_at} {@link #TURN_AT}, so it's
 * never the tick's due while running, and closed after the test, as the tick would have.
 */
final class KeptFromTheTick {

    /** The {@code turn_at} that keeps a running row out of every turn but the test's own. */
    static final String TURN_AT = "'infinity'";

    private final List<UUID> rows = new ArrayList<>();

    void add(UUID sessionId) {
        rows.add(sessionId);
    }

    /** Closes what the test left open: nothing waits on it as a backlog. */
    void close(JdbcTemplate jdbc, Clock clock) {
        for (var sessionId : rows) {
            jdbc.update(
                    "update metering.metered_sessions set ended_at = coalesce(ended_at, ?), closed_at = ?"
                            + " where session_id = ? and closed_at is null",
                    Timestamp.from(clock.instant()),
                    Timestamp.from(clock.instant()),
                    sessionId);
        }
        rows.clear();
    }
}
