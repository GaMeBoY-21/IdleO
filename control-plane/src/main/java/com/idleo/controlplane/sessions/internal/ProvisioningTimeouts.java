package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.images.CheckedImages;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.unit.DataSize;

/**
 * A session in PROVISIONING that hasn't reached RUNNING fails with reason {@code start_timeout}: nothing billed, hold
 * released. It guards against agents that accept and never start.
 *
 * <p>Once an agent says how far it has got downloading the job's files (ADR 0097), a start fails when that has stopped
 * moving for {@code sessions.staging-stall-timeout}, however long it has taken: a slow line isn't a failed start.
 * Until then, and for an agent that doesn't say, it has the base time plus its inputs' sizes at the staging rate
 * (ADR 0019, ADR 0022), and a session of the renter's own image {@code images.pull-time-limit} more for the host to
 * download it (ADR 0042), after which the host's runner has failed it itself. Safe with several instances: each takes
 * sessions the others haven't locked.
 */
@Component
class ProvisioningTimeouts {

    private static final Logger log = LoggerFactory.getLogger(ProvisioningTimeouts.class);
    private static final int BATCH = 50;

    private final SessionStore store;
    private final SessionHolds holds;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Duration timeout;
    private final Duration stallTimeout;
    private final long stagingBytesPerSecond;
    private final Duration pullTimeLimit;

    ProvisioningTimeouts(
            SessionStore store,
            SessionHolds holds,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            @Value("${sessions.provisioning-timeout}") Duration timeout,
            @Value("${sessions.staging-stall-timeout}") Duration stallTimeout,
            @Value("${sessions.input-staging-rate}") DataSize stagingRate,
            CheckedImages images) {
        this.pullTimeLimit = images.pullTimeLimit();
        this.store = store;
        this.holds = holds;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.timeout = timeout;
        this.stallTimeout = stallTimeout;
        this.stagingBytesPerSecond = stagingRate.toBytes();
        if (stagingBytesPerSecond <= 0) {
            throw new IllegalStateException("sessions.input-staging-rate must be above zero");
        }
    }

    @Scheduled(fixedDelayString = "${sessions.provisioning-sweep-interval}")
    void sweep() {
        try {
            transactions.executeWithoutResult(status -> {
                var stale = jdbc.sql("""
                                select s.id from sessions.sessions s
                                left join sessions.attempts a on a.session_id = s.id and a.attempt = s.attempt
                                where s.state = 'PROVISIONING'
                                  -- A laptop waiting on files still arriving, or still copying them, is
                                  -- UploadStalls' to judge: the time they take is the renter's line, not its own.
                                  and not exists (
                                      select 1 from sessions.session_inputs i
                                      join sessions.uploads u on u.id = i.upload_id
                                      where i.session_id = s.id and u.piece_bytes is not null
                                        and (u.status = 'pending'
                                             or a.staged_bytes < (select coalesce(sum(t.size_bytes), 0)
                                                                  from sessions.session_inputs j
                                                                  join sessions.uploads t on t.id = j.upload_id
                                                                  where j.session_id = s.id)))
                                  and case
                                      when a.staged_bytes is null then s.state_changed_at
                                          + make_interval(secs => :baseSeconds
                                              + case when s.image_id is null then 0 else :pullSeconds end
                                              + (select coalesce(sum(u.size_bytes), 0)
                                                 from sessions.session_inputs i
                                                 join sessions.uploads u on u.id = i.upload_id
                                                 where i.session_id = s.id) / :bytesPerSecond)
                                      else greatest(a.progress_at, s.state_changed_at)
                                          + make_interval(secs => :stallSeconds)
                                      end <= :now
                                order by s.state_changed_at
                                limit :limit
                                for update of s skip locked
                                """)
                        .param("baseSeconds", (double) timeout.toMillis() / 1000)
                        .param("pullSeconds", (double) pullTimeLimit.toMillis() / 1000)
                        .param("stallSeconds", (double) stallTimeout.toMillis() / 1000)
                        .param("bytesPerSecond", (double) stagingBytesPerSecond)
                        .param("now", Timestamp.from(store.now()))
                        .param("limit", BATCH)
                        .query(UUID.class)
                        .list();
                for (var sessionId : stale) {
                    if (store.transition(sessionId, SessionEvent.START_FAILED, "start_timeout", null, SessionStore.KEEP)
                            == SessionStore.Outcome.APPLIED) {
                        holds.releaseUnlessMetered(sessionId);
                        log.info("Session {} didn't start in time: failed, hold released", sessionId);
                    }
                }
            });
        } catch (RuntimeException e) {
            log.warn("The provisioning timeout sweep failed; it runs again shortly", e);
        }
    }
}
