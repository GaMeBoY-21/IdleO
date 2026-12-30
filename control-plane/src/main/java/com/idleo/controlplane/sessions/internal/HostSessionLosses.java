package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.agentgateway.SessionLosses;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class HostSessionLosses implements SessionLosses {

    private final JdbcClient jdbc;

    HostSessionLosses(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public int lost(UUID hostId, Instant from, Instant to) {
        return jdbc.sql("""
                        select count(*) from sessions.attempts
                        where host_id = :hostId and lost_reason is not null and ended_at >= :from and ended_at < :to
                        """)
                .param("hostId", hostId)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .query(Integer.class)
                .single();
    }
}
