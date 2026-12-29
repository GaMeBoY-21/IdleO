package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.Standby;
import com.idleo.controlplane.billing.CostMeter;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What each session's inputs keep in storage: each upload's size and files, shared among the sessions that used it, kept
 * until an upload's time after its last use.
 */
@Component
class SessionsCostMeter implements CostMeter {

    private record Stored(UUID sessionId, long bytes, long files) {}

    private final JdbcClient jdbc;
    private final long days;

    SessionsCostMeter(@Standby JdbcClient jdbc, UploadProperties uploads) {
        this.jdbc = jdbc;
        this.days = uploads.readyTtl().toDays();
    }

    @Override
    public Map<UUID, Usage> sessions(Collection<UUID> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        return jdbc
                .sql("""
                        select i.session_id, sum(u.size_bytes / n.uses) as bytes, sum(f.files / n.uses) as files
                        from sessions.session_inputs i
                        join sessions.uploads u on u.id = i.upload_id
                        cross join lateral (select count(distinct session_id) as uses from sessions.session_inputs
                                            where upload_id = i.upload_id) n
                        cross join lateral (select greatest(1, count(*)) as files from sessions.upload_files
                                            where upload_id = i.upload_id) f
                        where i.session_id in (:ids)
                        group by i.session_id
                        """)
                .param("ids", sessionIds)
                .query((rs, n) ->
                        new Stored(rs.getObject("session_id", UUID.class), rs.getLong("bytes"), rs.getLong("files")))
                .list()
                .stream()
                .collect(Collectors.toMap(
                        Stored::sessionId, stored -> new Usage(stored.bytes() * days, stored.files(), 0)));
    }
}
