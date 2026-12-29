package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.agentgateway.SessionStartProgress;
import java.sql.Timestamp;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * How far a host has got getting an attempt ready, from its heartbeats: the renter's own image coming down (ADR 0042),
 * then its inputs and checkpoint (ADR 0097). Kept on the attempt, only from the host that runs it and only while the
 * session is PROVISIONING, with when it last moved, which {@link ProvisioningTimeouts} goes by; shown on the session's
 * screen. None of it is charged: minute 0 starts when the job does.
 */
@Component
class StartProgress implements SessionStartProgress {

    private final SessionStore store;
    private final JdbcClient jdbc;
    private final SessionHints hints;

    StartProgress(SessionStore store, JdbcClient jdbc, SessionHints hints) {
        this.store = store;
        this.jdbc = jdbc;
        this.hints = hints;
    }

    @Override
    public void onImagePull(UUID hostId, UUID sessionId, int attempt, long doneBytes, long totalBytes) {
        int changed = jdbc.sql("""
                        update sessions.attempts a
                        set image_done_bytes = :done, image_total_bytes = :total,
                            progress_at = case when :done > a.image_done_bytes
                                               then cast(:now as timestamptz) else a.progress_at end
                        from sessions.sessions s
                        where s.id = a.session_id and a.session_id = :sessionId and a.attempt = :attempt
                          and a.host_id = :hostId and s.attempt = a.attempt and s.state = 'PROVISIONING'
                          and s.image_id is not null
                          and (a.image_done_bytes <> :done or a.image_total_bytes <> :total)
                        """)
                .param("done", doneBytes)
                .param("total", totalBytes)
                .param("now", Timestamp.from(store.now()))
                .param("sessionId", sessionId)
                .param("attempt", attempt)
                .param("hostId", hostId)
                .update();
        if (changed > 0) {
            hints.changed(sessionId);
        }
    }

    @Override
    public void onStaged(UUID hostId, UUID sessionId, int attempt, long stagedBytes) {
        int changed = jdbc.sql("""
                        update sessions.attempts a
                        set staged_bytes = :staged, progress_at = :now
                        from sessions.sessions s
                        where s.id = a.session_id and a.session_id = :sessionId and a.attempt = :attempt
                          and a.host_id = :hostId and s.attempt = a.attempt and s.state = 'PROVISIONING'
                          and (a.staged_bytes is null or a.staged_bytes < :staged)
                        """)
                .param("staged", stagedBytes)
                .param("now", Timestamp.from(store.now()))
                .param("sessionId", sessionId)
                .param("attempt", attempt)
                .param("hostId", hostId)
                .update();
        if (changed > 0) {
            hints.changed(sessionId);
        }
    }
}
