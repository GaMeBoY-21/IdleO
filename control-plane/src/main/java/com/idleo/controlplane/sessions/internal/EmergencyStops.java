package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.hosts.HostEmergencyStopped;
import gpu.agent.v1.Session.StopReason;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * The owner's emergency stop (ADR 0107): each job on the laptop is told to stop at once and counts as lost with it, so
 * the lost minutes aren't charged (ADR 0017) and the job moves, or ends, as its renter chose. A laptop that stopped
 * without internet has stopped already; this catches the control plane up.
 */
@Component
class EmergencyStops {

    private static final Logger log = LoggerFactory.getLogger(EmergencyStops.class);

    private final JdbcClient jdbc;
    private final SessionStops stops;
    private final HostLosses losses;

    EmergencyStops(JdbcClient jdbc, SessionStops stops, HostLosses losses) {
        this.jdbc = jdbc;
        this.stops = stops;
        this.losses = losses;
    }

    @ApplicationModuleListener
    void on(HostEmergencyStopped event) {
        record Running(UUID id, int attempt) {}
        var running = jdbc.sql("""
                        select id, attempt from sessions.sessions
                        where host_id = :hostId and state in ('PROVISIONING', 'RUNNING')
                        for update
                        """)
                .param("hostId", event.hostId())
                .query((rs, n) -> new Running(rs.getObject("id", UUID.class), rs.getInt("attempt")))
                .list();
        for (var session : running) {
            stops.queue(event.hostId(), session.id(), session.attempt(), StopReason.STOP_REASON_SUPERSEDED);
            if (losses.lost(session.id(), SessionProgress.OWNER_STOPPED)) {
                log.info("Session {} stopped by host {}'s owner", session.id(), event.hostId());
            }
        }
    }
}
