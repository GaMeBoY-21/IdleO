package com.idleo.controlplane;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** What a person has been told of one kind, for tests of what causes it: the listeners run after the commit, on their own threads. */
public final class Notices {

    private Notices() {}

    /** Their notices of {@code kind}, oldest first. */
    public static List<Map<String, Object>> of(JdbcTemplate jdbc, UUID userId, String kind) {
        return jdbc.queryForList(
                "select title, body, link, site from notifications.notifications where user_id = ? and kind = ? order by id",
                userId,
                kind);
    }

    /** The same, once there are {@code count} of them; whatever there is after 15 seconds. */
    public static List<Map<String, Object>> await(JdbcTemplate jdbc, UUID userId, String kind, int count)
            throws InterruptedException {
        var deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        var found = of(jdbc, userId, kind);
        while (found.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(50);
            found = of(jdbc, userId, kind);
        }
        return found;
    }
}
