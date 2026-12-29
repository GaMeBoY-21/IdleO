package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.Standby;
import com.idleo.controlplane.billing.CostMeter;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The emails sent about each session (a message names its session at the end of its dedupe key), and every other email, which
 * no session pays for.
 */
@Component
class NotificationsCostMeter implements CostMeter {

    private static final String SESSION_SUFFIX = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    private final JdbcClient jdbc;

    NotificationsCostMeter(@Standby JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<UUID, Usage> sessions(Collection<UUID> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        var found = new HashMap<UUID, Usage>();
        jdbc.sql("""
                        select split_part(dedupe_key, ':', 2) as session_id, count(*) as emails
                        from notifications.notifications
                        where email_sent_at is not null and split_part(dedupe_key, ':', 2) in (:ids)
                        group by 1
                        """)
                .param("ids", sessionIds.stream().map(UUID::toString).toList())
                .query((rs, n) ->
                        found.put(UUID.fromString(rs.getString("session_id")), new Usage(0, 0, rs.getLong("emails"))))
                .list();
        return found;
    }

    @Override
    public List<Counted> between(Instant from, Instant to) {
        long others = jdbc.sql("""
                        select count(*) from notifications.notifications
                        where email_sent_at >= :from and email_sent_at < :to
                          and split_part(dedupe_key, ':', 2) !~ :session
                        """)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .param("session", "^" + SESSION_SUFFIX + "$")
                .query(Long.class)
                .single();
        return List.of(new Counted("email", others));
    }
}
