package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.hosts.HostChecks;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Which laptops wait for a test job, or failed one (ADR 0093), in {@code hosts.host_checks}. */
@Service
class HostCheckService implements HostChecks {

    private final JdbcClient jdbc;
    private final HostActivation activation;
    private final Clock clock;

    HostCheckService(JdbcClient jdbc, HostActivation activation, Clock clock) {
        this.jdbc = jdbc;
        this.activation = activation;
        this.clock = clock;
    }

    @Override
    public Map<UUID, Instant> checking() {
        var waiting = new HashMap<UUID, Instant>();
        jdbc.sql("select host_id, since from hosts.host_checks where state = 'checking'")
                .query((rs, n) -> waiting.put(
                        rs.getObject("host_id", UUID.class),
                        rs.getTimestamp("since").toInstant()))
                .list();
        return waiting;
    }

    @Override
    @Transactional
    public void passed(UUID hostId) {
        activation.open(hostId, "checking", "its test job gave the right answer", AuditTrail.Actor.system("test-job"));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void stop(UUID hostId) {
        jdbc.sql("""
                        insert into hosts.host_checks (host_id, state, renter_id, since) values (:host, 'stopped', null, :now)
                        on conflict (host_id) do update set state = 'stopped', renter_id = null, since = excluded.since
                        where host_checks.state <> 'stopped'
                        """)
                .param("host", hostId)
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void allow(UUID hostId, String reason) {
        activation.open(hostId, "stopped", reason, AuditTrail.Actor.system("abuse-review"));
    }

    @Override
    public OptionalInt mostGflops(String gpuModel) {
        return GpuSpeeds.most(gpuModel);
    }
}
