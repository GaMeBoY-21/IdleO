package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.agentgateway.AgentPresence;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.hosts.HostGpus;
import com.idleo.controlplane.sessions.CreateSessionRequest;
import com.idleo.controlplane.sessions.SessionCosts;
import com.idleo.controlplane.sessions.Template;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one view of a session for its renter (ADR 0019): {@code GET /v1/sessions/{id}}, each row of the list, and
 * every {@code session} event on its stream are built here, so they never differ.
 */
@Component
class SessionViews {

    private final SessionStore store;
    private final CreditReservations reservations;
    private final ObjectProvider<SessionCosts> costs;
    private final HostGpus gpus;
    private final JdbcClient jdbc;
    private final TemplateCatalog catalog;
    private final AgentPresence presence;

    private final ExchangeRates rates;
    private final JsonMapper json;

    SessionViews(
            SessionStore store,
            CreditReservations reservations,
            ObjectProvider<SessionCosts> costs,
            HostGpus gpus,
            JdbcClient jdbc,
            TemplateCatalog catalog,
            AgentPresence presence,
            ExchangeRates rates,
            JsonMapper json) {
        this.json = json;
        this.rates = rates;
        this.store = store;
        this.reservations = reservations;
        this.costs = costs;
        this.gpus = gpus;
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.presence = presence;
    }

    record EventResponse(String state, String reason, Instant at) {}

    /**
     * The GPU that runs or ran the session's current or latest attempt: its model and memory, never the host.
     *
     * @param utilPct how busy it is now, 0 to 100, while the session runs; null when unknown or stale (ADR 0021)
     * @param tempC its temperature now, while the session runs; null when unknown or stale
     */
    record SessionGpu(
            String model,
            int vramMb,
            @Nullable Integer utilPct,
            @Nullable Integer tempC) {}

    /** One input: an upload of the renter's, or an https link the job fetches itself. */
    record SessionInputView(
            @Nullable UUID uploadId, @Nullable String url) {}

    /**
     * A complete checkpoint: its marker is in storage, written at {@code completedAt} on storage's clock (ADR 0095).
     *
     * @param sizeBytes what storage holds of it
     * @param gpuModel the GPU it was saved on, with its memory, driver and the image the job ran
     * @param step, cudaVersion, frameworks, contract what the job itself said, by the file its helper writes: its word
     * @param setAside we don't carry on from it: it was damaged, or a job failed at its start on it
     */
    record SessionCheckpoint(
            int attempt,
            int seq,
            Instant completedAt,
            @Nullable Long sizeBytes,
            @Nullable Long step,
            @Nullable String gpuModel,
            @Nullable Integer gpuVramMb,
            @Nullable String driverVersion,
            @Nullable String cudaVersion,
            @Nullable String image,
            Map<String, String> frameworks,
            @Nullable Integer contract,
            boolean setAside) {}

    /**
     * A renter's session.
     *
     * @param reservedPaise the credit held for it now
     * @param chargedPaise settled, less anything given back
     * @param accruedPaise billable by both witnesses but not settled yet
     * @param settled nothing about it will change any more: it has ended, its last settlement is posted and its hold
     *     released
     * @param endedAt when it reached its final state
     * @param gpu the GPU of its current or latest attempt; null before a host accepted it
     * @param checkpoints its complete checkpoints, oldest first
     * @param params its parameters, with presets and the template's defaults filled in
     * @param presets the option chosen for each of its template's preset questions
     * @param inputs what it reads, by the template's input names, in the template's order
     * @param imageId the renter's own image it runs (ADR 0042); null for a template with its own
     * @param image the image it runs, pinned by digest
     * @param currency what every amount and price here is in: minor units of the renter's currency (ADR 0066), whatever the
     *     field is called
     * @param pricePerHour its price an hour; {@code pricePaisePerMin} is that a minute, rounded up
     * @param hostsIn where the renter let its host be
     * @param conversion how the host's price became this one, when it's paid in another currency
     * @param imageDownload while PROVISIONING, how far its host has got downloading the renter's own image; null otherwise
     * @param filesDownload while PROVISIONING, how far its host has got downloading the job's files and the checkpoint it
     *     carries on from; null before that begins, otherwise, and from a host whose app doesn't say
     * @param internet what its job reaches (ADR 0081), as booked, for Run again to book the same
     * @param picked the GPU its renter picked; null when they left that to us
     * @param ifLost what happens if its laptop goes offline: its job moves to another, or stops
     * @param jobKind what losing its laptop would do now (ADR 0095): {@code resumable} carries on from a checkpoint,
     *     {@code restartable} starts again from the beginning, {@code not_repeatable} is never run again, and
     *     {@code ends_if_lost} ends unless it saves a checkpoint first
     * @param secrets the renter's secrets its job gets, by name (ADR 0088)
     */
    record SessionResponse(
            UUID id,
            String state,
            int attempt,
            @Nullable String errorCode,
            String templateId,
            @Nullable UUID hostId,
            @Nullable Integer pricePaisePerMin,
            int maxPricePaisePerMin,
            long maxSpendPaise,
            int vramNeededMb,
            int maxRuntimeSeconds,
            long reservedPaise,
            long chargedPaise,
            long accruedPaise,
            boolean lowCredit,
            boolean settled,
            List<EventResponse> events,
            Instant createdAt,
            @Nullable Instant startedAt,
            @Nullable Instant endedAt,
            @Nullable SessionGpu gpu,
            List<SessionCheckpoint> checkpoints,

            @Schema(additionalPropertiesSchema = CreateSessionRequest.ParamValue.class)
            Map<String, Object> params,

            Map<String, String> presets,
            Map<String, SessionInputView> inputs,
            @Nullable UUID imageId,
            String image,
            @Nullable ImageDownload imageDownload,
            @Nullable FilesDownload filesDownload,
            String currency,
            @Nullable Long pricePerHour,
            long maxPricePerHour,

            @Schema(allowableValues = {"anywhere", "my-country", "eu"})
            String hostsIn,

            @Nullable CurrencyConversion conversion,
            CreateSessionRequest.Internet internet,
            @Nullable PickedGpu picked,

            @Schema(allowableValues = {"move", "stop"}) String ifLost,

            @Schema(allowableValues = {"resumable", "restartable", "not_repeatable", "ends_if_lost"})
            String jobKind,

            List<CreateSessionRequest.SecretUse> secrets) {}

    /** The GPU its renter picked (ADR 0087), as it was when they did: never the laptop's own id. */
    record PickedGpu(String model, int vramMb) {}

    /**
     * How the host's price became the renter's, when the host is paid in another currency (ADR 0066): its own price an hour,
     * and the rates the booking locked, which every charge and refund of the session converts at.
     *
     * @param marginPercent our margin, in the renter's price already
     */
    record CurrencyConversion(
            String hostCurrency,
            long hostPricePerHour,
            BigDecimal marginPercent,
            LocalDate ratesOf,
            String ratesFrom) {}

    private @Nullable CurrencyConversion conversion(SessionStore.Session session) {
        var host = session.hostPrice();
        if (host == null || host.currency().equals(session.maxSpend().currency()) || session.quoteId() == null) {
            return null;
        }
        var quote = rates.quote(session.quoteId()).orElseThrow();
        return new CurrencyConversion(
                host.perHour().currencyCode(),
                host.perHour().minorUnits(),
                BigDecimal.valueOf(quote.marginBasisPoints(), 2),
                java.util.Objects.requireNonNull(quote.asOf()),
                java.util.Objects.requireNonNull(quote.source()));
    }

    /** The renter's own image coming down to its host, before minute 0 (never charged). */
    record ImageDownload(long doneBytes, long totalBytes) {}

    /** The job's files coming down to its host, before minute 0 (never charged). */
    record FilesDownload(long doneBytes, long totalBytes) {}

    SessionResponse of(SessionStore.Session session) {
        return of(List.of(session)).getFirst();
    }

    /** These sessions, in their order: what each is made of is read for all of them at once (ADR 0065). */
    List<SessionResponse> of(List<SessionStore.Session> sessions) {
        if (sessions.isEmpty()) {
            return List.of();
        }
        var ids = sessions.stream().map(SessionStore.Session::id).toList();
        var costs = this.costs.getIfAvailable();
        var parts = new Parts(
                costs == null ? Map.of() : costs.of(ids),
                reservations.held(ids),
                store.events(ids),
                gpus(sessions),
                checkpoints(ids));
        return sessions.stream().map(session -> of(session, parts)).toList();
    }

    /** What the views are made of, by session. */
    private record Parts(
            Map<UUID, SessionCosts.Cost> costs,
            Map<UUID, Money> held,
            Map<UUID, List<SessionStore.Event>> events,
            Map<UUID, SessionGpu> gpus,
            Map<UUID, List<SessionCheckpoint>> checkpoints) {}

    private SessionResponse of(SessionStore.Session session, Parts parts) {
        var cost = parts.costs().getOrDefault(session.id(), SessionCosts.Cost.NONE);
        var held = Optional.ofNullable(parts.held().get(session.id()));
        boolean ended = session.state().isFinal;
        boolean settled = settled(session, held.isPresent(), cost);
        boolean matched = session.state() != SessionState.REQUESTED && session.hostId() != null;
        return new SessionResponse(
                session.id(),
                session.state().name(),
                session.attempt(),
                session.errorCode(),
                session.templateId(),
                matched ? session.hostId() : null,
                session.price() == null ? null : session.price().perMinuteRoundedUp(),
                session.maxPrice().perMinuteRoundedUp(),
                session.maxSpend().minorUnits(),
                session.vramNeededMb(),
                session.maxRuntimeSeconds(),
                held.map(paise -> paise.minorUnits()).orElse(0L),
                cost.chargedPaise(),
                cost.accruedPaise(),
                cost.lowCredit(),
                settled,
                parts.events().getOrDefault(session.id(), List.of()).stream()
                        .map(event -> new EventResponse(event.toState(), event.reason(), event.at()))
                        .toList(),
                session.createdAt(),
                session.startedAt(),
                ended ? session.stateChangedAt() : null,
                parts.gpus().get(session.id()),
                parts.checkpoints().getOrDefault(session.id(), List.of()),
                params(session),
                session.presets(),
                inputs(session),
                session.imageId(),
                session.imageDigest(),
                session.state() == SessionState.PROVISIONING && session.imageId() != null ? download(session) : null,
                session.state() == SessionState.PROVISIONING ? filesDownload(session) : null,
                session.maxSpend().currencyCode(),
                session.price() == null ? null : session.price().perHour().minorUnits(),
                session.maxPrice().perHour().minorUnits(),
                session.hostsIn().code(),
                conversion(session),
                new CreateSessionRequest.Internet(
                        session.internet().mode(), session.internet().sites()),
                session.choice().gpu() == null || session.choice().vramMb() == null
                        ? null
                        : new PickedGpu(session.choice().gpu(), session.choice().vramMb()),
                session.choice().stopsIfLost() ? SessionStore.Choice.STOP : SessionStore.Choice.MOVE,
                jobKind(session, parts.checkpoints().getOrDefault(session.id(), List.of())),
                session.secrets());
    }

    private String jobKind(SessionStore.Session session, List<SessionCheckpoint> saved) {
        if (session.choice().stopsIfLost()) {
            return "not_repeatable";
        }
        if (saved.stream().anyMatch(checkpoint -> !checkpoint.setAside())
                || catalog.find(session.templateId())
                        .map(Template::alwaysCheckpoints)
                        .orElse(false)) {
            return "resumable";
        }
        return session.choice().mayStartAgain() ? "restartable" : "ends_if_lost";
    }

    private @Nullable ImageDownload download(SessionStore.Session session) {
        return jdbc.sql("""
                        select image_done_bytes, image_total_bytes from sessions.attempts
                        where session_id = :id and attempt = :attempt
                        """)
                .param("id", session.id())
                .param("attempt", session.attempt())
                .query((rs, n) -> new ImageDownload(rs.getLong(1), rs.getLong(2)))
                .optional()
                .orElse(null);
    }

    private @Nullable FilesDownload filesDownload(SessionStore.Session session) {
        return jdbc.sql("""
                        select a.staged_bytes,
                               (select coalesce(sum(u.size_bytes), 0)
                                from sessions.session_inputs i
                                join sessions.uploads u on u.id = i.upload_id
                                where i.session_id = a.session_id)
                             + coalesce((select c.size_bytes from sessions.checkpoints c
                                         where c.session_id = a.session_id and c.attempt = a.resume_from_attempt
                                           and c.step = a.resume_from_seq), 0) as total_bytes
                        from sessions.attempts a
                        where a.session_id = :id and a.attempt = :attempt and a.staged_bytes is not null
                        """)
                .param("id", session.id())
                .param("attempt", session.attempt())
                // The checkpoint's marker comes down too, so what has arrived can pass the sizes by a little.
                .query((rs, n) -> new FilesDownload(Math.min(rs.getLong(1), rs.getLong(2)), rs.getLong(2)))
                .optional()
                .filter(files -> files.totalBytes() > 0)
                .orElse(null);
    }

    /** The session's inputs in its template's order. */
    private Map<String, SessionInputView> inputs(SessionStore.Session session) {
        var order = catalog.find(session.templateId())
                .map(template ->
                        template.inputs().stream().map(Template.Input::name).toList())
                .orElse(List.of());
        var ordered = new LinkedHashMap<String, SessionInputView>();
        session.inputs().stream()
                .sorted(java.util.Comparator.comparingInt(input -> {
                    int at = order.indexOf(input.name());
                    return at < 0 ? Integer.MAX_VALUE : at;
                }))
                .forEach(input -> ordered.put(input.name(), new SessionInputView(input.uploadId(), input.url())));
        return ordered;
    }

    /** The session's parameters in its template's order. */
    private Map<String, Object> params(SessionStore.Session session) {
        var ordered = new LinkedHashMap<String, Object>();
        catalog.find(session.templateId())
                .ifPresent(template -> template.params().stream()
                        .map(Template.Param::name)
                        .filter(session.params()::containsKey)
                        .forEach(name -> ordered.put(name, session.params().get(name))));
        session.params().forEach(ordered::putIfAbsent);
        return ordered;
    }

    /** Nothing about the session will change any more. */
    boolean settled(SessionStore.Session session) {
        var costs = this.costs.getIfAvailable();
        return settled(
                session,
                reservations.held(session.id()).isPresent(),
                costs == null ? SessionCosts.Cost.NONE : costs.of(session.id()));
    }

    /** A session that ran is settled once metering has closed it; one that never ran, once its hold is gone. */
    private static boolean settled(SessionStore.Session session, boolean held, SessionCosts.Cost cost) {
        return session.state().isFinal && !held && (session.startedAt() == null || cost.closed());
    }

    /**
     * The GPU of each session's latest attempt, with what presence says of it now while the session runs: only a running
     * session's renter sees that, and not once its host isn't live (its last heartbeat is too old).
     */
    private Map<UUID, SessionGpu> gpus(List<SessionStore.Session> sessions) {
        record Ran(UUID sessionId, UUID hostId, String gpuUuid) {}
        var ran = jdbc.sql("""
                        select distinct on (session_id) session_id, host_id, gpu_uuids[1] as gpu_uuid
                        from sessions.attempts where session_id in (:sessionIds) order by session_id, attempt desc
                        """)
                .param(
                        "sessionIds",
                        sessions.stream().map(SessionStore.Session::id).toList())
                .query((rs, n) -> new Ran(
                        rs.getObject("session_id", UUID.class),
                        rs.getObject("host_id", UUID.class),
                        rs.getString("gpu_uuid")))
                .list();
        var running = sessions.stream()
                .filter(session -> session.state() == SessionState.RUNNING)
                .map(SessionStore.Session::id)
                .collect(Collectors.toSet());
        var known = gpus.reportedBy(ran.stream().map(Ran::hostId).collect(Collectors.toSet()));
        var working = ran.stream()
                .filter(attempt -> running.contains(attempt.sessionId()))
                .map(Ran::hostId)
                .collect(Collectors.toSet());
        var live = working.isEmpty() ? Map.<UUID, AgentPresence.LiveAgent>of() : presence.live(working);
        var views = new HashMap<UUID, SessionGpu>();
        for (var attempt : ran) {
            var gpu = known.getOrDefault(attempt.hostId(), Map.of()).get(attempt.gpuUuid());
            if (gpu != null) {
                var agent = running.contains(attempt.sessionId()) ? live.get(attempt.hostId()) : null;
                var reading =
                        agent == null ? null : agent.gpu(attempt.gpuUuid()).orElse(null);
                views.put(
                        attempt.sessionId(),
                        new SessionGpu(
                                gpu.model(),
                                gpu.vramMb(),
                                reading == null ? null : reading.utilPct(),
                                reading == null ? null : reading.tempC()));
            }
        }
        return views;
    }

    private Map<UUID, List<SessionCheckpoint>> checkpoints(List<UUID> sessionIds) {
        var checkpoints = new HashMap<UUID, List<SessionCheckpoint>>();
        jdbc.sql("""
                        select session_id, attempt, step, completed_at, size_bytes, job_step, gpu_model, gpu_vram_mb,
                               driver_version, cuda_version, image, frameworks, contract, set_aside_at
                        from sessions.checkpoints
                        where session_id in (:sessionIds) order by completed_at, attempt, step
                        """).param("sessionIds", sessionIds).query(rs -> {
            checkpoints
                    .computeIfAbsent(rs.getObject("session_id", UUID.class), id -> new ArrayList<>())
                    .add(new SessionCheckpoint(
                            rs.getInt("attempt"),
                            rs.getInt("step"),
                            rs.getTimestamp("completed_at").toInstant(),
                            rs.getObject("size_bytes", Long.class),
                            rs.getObject("job_step", Long.class),
                            rs.getString("gpu_model"),
                            rs.getObject("gpu_vram_mb", Integer.class),
                            rs.getString("driver_version"),
                            rs.getString("cuda_version"),
                            rs.getString("image"),
                            frameworks(rs.getString("frameworks")),
                            rs.getObject("contract", Integer.class),
                            rs.getTimestamp("set_aside_at") != null));
        });
        return checkpoints;
    }

    private Map<String, String> frameworks(@Nullable String stored) {
        if (stored == null) {
            return Map.of();
        }
        var frameworks = new java.util.TreeMap<String, String>();
        for (var named : json.readTree(stored).properties()) {
            frameworks.put(named.getKey(), named.getValue().asString(""));
        }
        return frameworks;
    }
}
