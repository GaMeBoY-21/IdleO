package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.agentgateway.AgentCommands;
import com.idleo.controlplane.agentgateway.SessionCredentials;
import com.idleo.controlplane.images.CheckedImages;
import gpu.agent.v1.AgentGateway.OpenStreamResponse;
import gpu.agent.v1.Session.CheckpointRef;
import gpu.agent.v1.Session.Credentials;
import gpu.agent.v1.Session.FilePieces;
import gpu.agent.v1.Session.JobSecret;
import gpu.agent.v1.Session.RefreshCredentials;
import gpu.agent.v1.Session.StartSession;
import gpu.agent.v1.Session.StoragePermission;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Starting an attempt (ADR 0016). When a host accepts, the attempt is recorded and its StartSession queued
 * in the same transaction, without credentials. At each delivery the agent gateway asks for credentials
 * through {@link SessionCredentials}: fresh storage grants for the current attempt, and for a renter's own private
 * image its registry token (ADR 0042), and the secrets its renter named for it (ADR 0088), each opened for this
 * delivery; none of it is ever stored. Once the StartSession is on
 * the wire, the agent holds a lease, recorded as the send time plus the lease's length.
 */
@Component
@EnableConfigurationProperties(LeaseProperties.class)
class SessionStarts implements SessionCredentials {

    static final String COMMAND_TYPE = "start_session";

    private final JdbcClient jdbc;
    private final AgentCommands commands;
    private final SessionJobs jobs;
    private final StorageGrants grants;
    private final SessionStorage storage;
    private final LeaseProperties leases;
    private final IdGenerator ids;
    private final SessionStore store;
    private final LeaseBook leaseBook;
    private final Checkpoints checkpoints;
    private final CheckedImages images;
    private final JobSecrets secrets;
    private final InputArrivals arrivals;

    SessionStarts(
            JdbcClient jdbc,
            AgentCommands commands,
            SessionJobs jobs,
            StorageGrants grants,
            SessionStorage storage,
            LeaseProperties leases,
            IdGenerator ids,
            SessionStore store,
            LeaseBook leaseBook,
            Checkpoints checkpoints,
            CheckedImages images,
            JobSecrets secrets,
            InputArrivals arrivals) {
        this.secrets = secrets;
        this.arrivals = arrivals;
        this.images = images;
        this.jdbc = jdbc;
        this.commands = commands;
        this.jobs = jobs;
        this.grants = grants;
        this.storage = storage;
        this.leases = leases;
        this.ids = ids;
        this.store = store;
        this.leaseBook = leaseBook;
        this.checkpoints = checkpoints;
    }

    /** Records the session's current attempt on its host and queues the attempt's StartSession. */
    @Transactional(propagation = Propagation.MANDATORY)
    void queue(SessionStore.Session session, String gpuUuid) {
        var hostId = Objects.requireNonNull(session.hostId(), "an accepted session has a host");
        var built =
                jobs.spec(session).orElseThrow(() -> new IllegalStateException("No template " + session.templateId()));
        var commandId = ids.newId();
        int minuteIndexBase = minuteIndexBase(session);
        var resumeFrom = session.attempt() == 1 ? null : newestCompleteCheckpoint(session.id(), session.attempt());
        var price = Objects.requireNonNull(session.price(), "an accepted session has a price");
        var hostPrice = Objects.requireNonNull(session.hostPrice());
        var spec = built.toBuilder();
        // What its offer said it gets of this laptop's memory.
        jdbc.sql("select memory_mb from sessions.sessions where id = :id and memory_mb is not null")
                .param("id", session.id())
                .query(Integer.class)
                .optional()
                .ifPresent(spec::setMemoryMb);
        if (session.attempt() > 1) {
            // A job that moves runs the same image it did (ADR 0095), whatever the catalog names by now, and its
            // disk has room for the checkpoint it carries on from.
            jdbc.sql("""
                            select image from sessions.attempts
                            where session_id = :id and image is not null order by attempt limit 1
                            """)
                    .param("id", session.id())
                    .query(String.class)
                    .optional()
                    .ifPresent(spec::setImage);
            if (resumeFrom != null) {
                long held = checkpoints.held(session.id()).sizeBytes();
                spec.setScratchMb(Math.toIntExact(
                        Math.min(Integer.MAX_VALUE, spec.getScratchMb() + Math.ceilDiv(held, 1024L * 1024))));
            }
        }
        jdbc.sql("""
                        insert into sessions.attempts
                            (session_id, attempt, host_id, gpu_uuids, command_id, minute_index_base,
                             resume_from_attempt, resume_from_seq, price_paise_per_min, price_per_hour, currency,
                             host_price_per_hour, host_currency, fx_quote_id, created_at, image, memory_mb)
                        values (:sessionId, :attempt, :hostId, :gpuUuids, :commandId, :base,
                                :resumeAttempt, :resumeSeq, :perMinute, :perHour, :currency, :hostPerHour, :hostCurrency,
                                :quoteId, :now, :image, :memory)
                        """)
                .param("sessionId", session.id())
                .param("attempt", session.attempt())
                .param("image", spec.getImage())
                .param("memory", spec.getMemoryMb())
                .param("hostId", hostId)
                .param("gpuUuids", new String[] {gpuUuid})
                .param("commandId", commandId)
                .param("base", minuteIndexBase)
                .param("resumeAttempt", resumeFrom == null ? null : resumeFrom.attempt())
                .param("resumeSeq", resumeFrom == null ? null : resumeFrom.seq())
                .param("perMinute", price.perMinuteRoundedUp())
                .param("perHour", price.perHour().minorUnits())
                .param("currency", price.perHour().currencyCode())
                .param("hostPerHour", hostPrice.perHour().minorUnits())
                .param("hostCurrency", hostPrice.perHour().currencyCode())
                .param("quoteId", hostPrice.currency().equals(price.currency()) ? null : session.quoteId())
                .param("now", Timestamp.from(store.now()))
                .update();
        var start = StartSession.newBuilder()
                .setSessionId(session.id().toString())
                .setCommandId(commandId.toString())
                .setAttempt(session.attempt())
                .setSpec(spec)
                .setLeaseTtl(SessionSpecs.duration(leases.ttl()))
                .setMinuteIndexBase(minuteIndexBase)
                .addGpuUuids(gpuUuid)
                .setSecretCount(session.secrets().size());
        start.addAllInputs(jobs.inputRefs(session));
        if (resumeFrom != null) {
            start.setResumeFrom(CheckpointRef.newBuilder()
                    .setPrefix(StorageLayout.checkpointsPrefix(session.id(), resumeFrom.attempt()))
                    .setSeq(resumeFrom.seq()));
        }
        commands.enqueue(
                hostId,
                session.id(),
                COMMAND_TYPE,
                OpenStreamResponse.newBuilder().setStartSession(start),
                null,
                true);
    }

    /**
     * The session-wide minute index of this attempt's first minute, from the control plane's own clock (ADR
     * 0007): 0 until any attempt has run; after that, one past the minutes since the session's minute 0, so
     * it never lands on a minute an earlier attempt may have reported.
     */
    private int minuteIndexBase(SessionStore.Session session) {
        if (session.startedAt() == null) {
            return 0;
        }
        return Math.toIntExact(
                Duration.between(session.startedAt(), store.now()).toMinutes() + 1);
    }

    /**
     * The newest checkpoint of an earlier attempt whose completion marker is in storage (proto/README.md
     * "Resume"): storage is listed, not the agent's word or only what was reported, so a checkpoint finished
     * just before its host died still counts. A later attempt only starts after the earlier one is fenced,
     * so a higher attempt's checkpoint is always newer. It's recorded if it wasn't yet.
     */
    private StorageGrants.@Nullable ResumeFrom newestCompleteCheckpoint(UUID sessionId, int attempt) {
        for (int earlier = attempt - 1; earlier >= 1; earlier--) {
            var newest = checkpoints.newest(sessionId, earlier);
            if (newest.isPresent()) {
                return new StorageGrants.ResumeFrom(earlier, newest.get().seq());
            }
        }
        return null;
    }

    @Override
    public List<FilePieces> pieces(StartSession start) {
        return arrivals.present(UUID.fromString(start.getSessionId()));
    }

    @Override
    public Optional<Credentials> mint(UUID hostId, StartSession start) {
        var sessionId = UUID.fromString(start.getSessionId());
        record Current(
                @Nullable Integer resumeAttempt, @Nullable Integer resumeSeq) {}
        // The session's row stays locked until the delivery that sends this start has recorded it. A cancel
        // meanwhile waits, then sees the start was sent and tells the agent to stop; one that came first has
        // ended the attempt, so the start is withdrawn, never sent. Taken first, it also keeps the delivery's
        // locks in the cancel's order (the session, then its attempt), so the two can't deadlock.
        var current = jdbc.sql("""
                        select a.resume_from_attempt, a.resume_from_seq
                        from sessions.sessions s
                        join sessions.attempts a on a.session_id = s.id and a.attempt = s.attempt
                        where s.id = :sessionId and s.attempt = :attempt and s.host_id = :hostId
                          and a.command_id = :commandId and s.state in ('PROVISIONING', 'RUNNING')
                        for update of s
                        """)
                .param("sessionId", sessionId)
                .param("attempt", start.getAttempt())
                .param("hostId", hostId)
                .param("commandId", UUID.fromString(start.getCommandId()))
                .query((rs, n) -> new Current(
                        rs.getObject("resume_from_attempt", Integer.class),
                        rs.getObject("resume_from_seq", Integer.class)))
                .optional();
        if (current.isEmpty()) {
            return Optional.empty();
        }
        var credentials =
                credentials(
                        sessionId,
                        start.getAttempt(),
                        current.get().resumeAttempt(),
                        current.get().resumeSeq())
                        .toBuilder();
        // The image is pulled once, when the attempt starts: only the StartSession carries its token, never a refresh.
        var session = store.find(sessionId);
        session.map(SessionStore.Session::imageId)
                .flatMap(images::pullLogin)
                .ifPresent(login ->
                        credentials.setRegistryUsername(login.username()).setRegistryToken(login.token()));
        // So do the renter's secrets, which the job reads once it starts and the agent keeps nowhere but in memory.
        session.ifPresent(found -> secrets.forJob(found.renterId(), found.secrets())
                .forEach(secret -> credentials.addSecrets(JobSecret.newBuilder()
                        .setName(secret.name())
                        .setValue(secret.value())
                        .setVariable(secret.variable()))));
        return Optional.of(credentials.build());
    }

    /** Fresh grants for the attempt: its own folder, and its uploaded inputs and resume checkpoint to read. */
    private Credentials credentials(
            UUID sessionId, int attempt, @Nullable Integer resumeAttempt, @Nullable Integer resumeSeq) {
        var resumeFrom = resumeAttempt == null || resumeSeq == null
                ? null
                : new StorageGrants.ResumeFrom(resumeAttempt, resumeSeq);
        var inputPrefixes = store.find(sessionId).stream()
                .flatMap(session -> jobs.uploads(session).stream())
                .map(named -> named.upload().prefix())
                .distinct()
                .toList();
        var minted = grants.mint(sessionId, attempt, resumeFrom, inputPrefixes);
        var credentials = Credentials.newBuilder().setAttemptGrant(message(minted.attemptGrant()));
        if (minted.readGrant() != null) {
            credentials.setReadGrant(message(minted.readGrant()));
        }
        return credentials.build();
    }

    @Override
    public Optional<Credentials> mintRefresh(UUID hostId, RefreshCredentials refresh) {
        var sessionId = UUID.fromString(refresh.getSessionId());
        record Current(
                @Nullable Integer resumeAttempt, @Nullable Integer resumeSeq) {}
        return jdbc.sql("""
                        select a.resume_from_attempt, a.resume_from_seq
                        from sessions.sessions s
                        join sessions.attempts a on a.session_id = s.id and a.attempt = s.attempt
                        where s.id = :sessionId and s.attempt = :attempt and s.host_id = :hostId
                          and s.state in ('PROVISIONING', 'RUNNING', 'FINISHING') and a.ended_at is null
                        """)
                .param("sessionId", sessionId)
                .param("attempt", refresh.getAttempt())
                .param("hostId", hostId)
                .query((rs, n) -> new Current(
                        rs.getObject("resume_from_attempt", Integer.class),
                        rs.getObject("resume_from_seq", Integer.class)))
                .optional()
                .map(current ->
                        credentials(sessionId, refresh.getAttempt(), current.resumeAttempt(), current.resumeSeq()));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void refreshed(UUID hostId, RefreshCredentials refresh, Instant sentAt) {
        jdbc.sql("""
                        update sessions.attempts set grants_minted_at = :at, refresh_queued_at = null
                        where session_id = :sessionId and attempt = :attempt and host_id = :hostId
                        """)
                .param("at", Timestamp.from(sentAt))
                .param("sessionId", UUID.fromString(refresh.getSessionId()))
                .param("attempt", refresh.getAttempt())
                .param("hostId", hostId)
                .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void delivered(UUID hostId, StartSession start, Instant sentAt) {
        var sessionId = UUID.fromString(start.getSessionId());
        jdbc.sql("""
                        update sessions.attempts
                        set start_delivered_at = coalesce(start_delivered_at, :at), grants_minted_at = :at
                        where session_id = :sessionId and attempt = :attempt and command_id = :commandId
                        """)
                .param("at", Timestamp.from(sentAt))
                .param("sessionId", sessionId)
                .param("attempt", start.getAttempt())
                .param("commandId", UUID.fromString(start.getCommandId()))
                .update();
        // The agent counts its lease from receipt, which is after this send. A redelivery never shortens it.
        if (jdbc.sql("""
                                update sessions.sessions set lease_expires_at = greatest(lease_expires_at, :expiresAt)
                                where id = :sessionId and attempt = :attempt and host_id = :hostId
                                  and state in ('PROVISIONING', 'RUNNING')
                                """)
                        .param("expiresAt", Timestamp.from(sentAt.plus(leases.ttl())))
                        .param("sessionId", sessionId)
                        .param("attempt", start.getAttempt())
                        .param("hostId", hostId)
                        .update()
                == 1) {
            leaseBook.record(sessionId, start.getAttempt(), sentAt, leases.ttl());
        }
    }

    @Override
    public SpeedTest speedTest(UUID hostId) {
        return new SpeedTest(message(grants.speedTest(hostId)), StorageLayout.speedTestKey(hostId));
    }

    private static gpu.agent.v1.Session.StorageGrant message(StorageGrant grant) {
        return gpu.agent.v1.Session.StorageGrant.newBuilder()
                .setEndpoint(grant.endpoint())
                .setBucket(grant.bucket())
                .setAccessKeyId(grant.accessKeyId())
                .setSecretAccessKey(grant.secretAccessKey())
                .setSessionToken(grant.sessionToken())
                .addAllPrefixes(grant.prefixes())
                .setPermission(
                        grant.readWrite()
                                ? StoragePermission.STORAGE_PERMISSION_READ_WRITE
                                : StoragePermission.STORAGE_PERMISSION_READ_ONLY)
                .setExpiresIn(SessionSpecs.duration(grant.ttl()))
                .build();
    }
}
