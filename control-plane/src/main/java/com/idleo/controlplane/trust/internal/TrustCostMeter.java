package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.RetentionPeriods;
import com.idleo.controlplane.Standby;
import com.idleo.controlplane.billing.CostMeter;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** What each job wrote to storage, from what storage itself listed ({@code trust.session_evidence}). */
@Component
class TrustCostMeter implements CostMeter {

    private record Stored(UUID sessionId, long kept, long checkpoints, long writes) {}

    private final JdbcClient jdbc;
    private final long outputDays;
    private final long checkpointDays;

    TrustCostMeter(@Standby JdbcClient jdbc, RetentionPeriods retention) {
        this.jdbc = jdbc;
        this.outputDays = retention.of("outputs").toDays();
        this.checkpointDays = retention.of("checkpoints").toDays();
    }

    @Override
    public Map<UUID, Usage> sessions(Collection<UUID> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        return jdbc
                .sql("""
                        select session_id, sum(logs_bytes + outputs_bytes) as kept, sum(checkpoints_bytes) as checkpoints,
                               sum(logs_files + checkpoints_files + outputs_files) as writes
                        from trust.session_evidence where session_id in (:ids) group by session_id
                        """)
                .param("ids", sessionIds)
                .query((rs, n) -> new Stored(
                        rs.getObject("session_id", UUID.class),
                        rs.getLong("kept"),
                        rs.getLong("checkpoints"),
                        rs.getLong("writes")))
                .list()
                .stream()
                .collect(Collectors.toMap(
                        Stored::sessionId,
                        stored -> new Usage(
                                stored.kept() * outputDays + stored.checkpoints() * checkpointDays,
                                stored.writes(),
                                0)));
    }
}
