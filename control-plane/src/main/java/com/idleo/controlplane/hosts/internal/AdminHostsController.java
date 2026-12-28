package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.AdminList;
import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.AdminReason;
import com.idleo.controlplane.AdminTagged;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.NoContactDetails;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.hosts.HostPresence;
import com.idleo.controlplane.hosts.HostTelemetry;
import com.idleo.controlplane.identity.Approvals;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.PersonalDataAccess;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Hosts, for the admin console (ADR 0027): find them, read one in full, and activate, suspend or revoke its
 * certificates. Activating and suspending call the same service as {@code activate-host} and {@code suspend-host}.
 */
@RestController
@RequestMapping("/admin/v1/hosts")
@ConditionalOnWebApplication
class AdminHostsController {

    static final String REACTIVATE = "host.reactivate";

    private final JdbcClient jdbc;
    private final HostRepository hosts;
    private final HostActivation activation;
    private final HostCertificateService certificates;
    private final HostPresence presence;
    private final HostTelemetry telemetry;
    private final AuditTrail audit;
    private final HostScoreService scores;
    private final SelfTestRuns selfTests;
    private final Approvals approvals;
    private final PersonalDataAccess accessLog;
    private final AdminTagged tagged;
    private final GpuSpeeds speeds;
    private final JsonMapper json = JsonMapper.builder().build();
    private static final TypeReference<List<AdminSelfTestCheck>> SELF_TEST_CHECKS = new TypeReference<>() {};

    AdminHostsController(
            JdbcClient jdbc,
            HostRepository hosts,
            HostActivation activation,
            HostCertificateService certificates,
            HostPresence presence,
            HostTelemetry telemetry,
            AuditTrail audit,
            HostScoreService scores,
            SelfTestRuns selfTests,
            Approvals approvals,
            PersonalDataAccess accessLog,
            AdminTagged tagged,
            GpuSpeeds speeds) {
        this.speeds = speeds;
        this.accessLog = accessLog;
        this.tagged = tagged;
        this.approvals = approvals;
        this.scores = scores;
        this.selfTests = selfTests;
        this.jdbc = jdbc;
        this.hosts = hosts;
        this.activation = activation;
        this.certificates = certificates;
        this.presence = presence;
        this.telemetry = telemetry;
        this.audit = audit;
    }

    /**
     * A host in a list: who owns it, its status, whether its agent is connected ({@code presence} UNKNOWN when presence
     * couldn't be read), and its GPUs' models.
     */
    record AdminHostSummary(
            UUID id,
            UUID ownerId,
            String name,
            String status,
            boolean online,
            HostPresence.State presence,
            List<String> gpuModels,
            Instant createdAt,
            @Nullable Instant lastSeenAt,
            long version) {}

    record AdminHostPage(
            List<AdminHostSummary> hosts, @Nullable String nextCursor) {}

    /** One GPU the agent reported; {@code goneAt} is when it stopped reporting it. */
    record AdminHostGpu(
            String uuid,
            String model,
            int vramMb,
            @Nullable String driverVersion,
            Instant firstSeenAt,
            Instant lastReportedAt,
            @Nullable Instant goneAt,
            @Nullable AdminGpuSpeed speed) {}

    /**
     * How fast a GPU calculated in its laptop's last full self-test (ADR 0087): billions of 32-bit calculations a second, by
     * which method, for how long and when. {@code state} is shown (renters see it), held (it waits for an admin, and {@code
     * why} says what's wrong with it) or hidden.
     */
    record AdminGpuSpeed(
            int gflops,
            int method,
            int seconds,
            Instant measuredAt,
            String state,
            @Nullable String why) {}

    /** What the laptop is besides its GPUs, as its app says; a figure it didn't report is null. */
    record AdminMachine(
            @Nullable String cpu,
            @Nullable Integer cpuCores,
            @Nullable Integer memoryMb,
            @Nullable Integer diskMb,
            @Nullable Integer jobMemoryMb,
            Instant reportedAt) {}

    /**
     * Why a laptop isn't open to renters though nobody suspended it (ADR 0093): {@code checking}, approved and waiting for its first test
     * job, or {@code stopped} by one that failed, until its review is decided.
     */
    record AdminHostCheck(
            @Schema(allowableValues = {"checking", "stopped"})
            String state,

            Instant since) {}

    /** Whether renters see a speed that was held, and why. */
    record GpuSpeedDecision(
            @NotNull Boolean show,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {}

    /** One certificate issued to the host's agent, by its serial in hex. */
    record AdminHostCertificate(
            String serial,
            Instant notBefore,
            Instant notAfter,
            @Nullable Instant revokedAt,
            Instant createdAt) {}

    /** One change of the host's status: from, to, why and by whom. */
    record AdminHostStatusChange(String from, String to, String reason, String changedBy, Instant at) {}

    /** One check of the agent's self-test: its name, whether it passed, what it found and how long it took. */
    record AdminSelfTestCheck(String name, boolean passed, String detail, long tookMs) {}

    /** The agent's latest self-test, shown beside Activate: every check, and the agent and distro it ran on. */
    record AdminSelfTest(
            boolean passed,
            String distroVersion,
            @Nullable String agentVersion,
            List<AdminSelfTestCheck> checks,
            Instant reportedAt) {}

    /**
     * The host score in numbers, as of {@code computedAt}: {@code
     * reliability} and {@code bandwidth} from 0 to 1, the scheduler's two inputs; what reliability was made of (the
     * session and self-test records, each a Bayesian average over the last 30 days, {@code ratingScore} from renters'
     * smoothed stars over 90 days, and the {@code penalty} taken off
     * for upheld reports and admin flags, with their counts); and {@code speedKbps}, the mean of the last upload and
     * download. Empty until the first is worked out.
     */
    record AdminScore(
            double reliability,
            double bandwidth,
            double sessionScore,
            double selfTestScore,
            double ratingScore,
            double penalty,
            int sessionsFinished,
            int sessionsLost,
            int selfTestsPassed,
            int selfTestsFailed,
            int reportsUpheld,
            int flags,
            @Nullable Integer speedKbps,
            String label,
            Instant computedAt) {}

    /** How the latest update offered to the host went: {@code outcome} is installed, rolled_back, failed_verify or failed_download. */
    record AdminUpdateResult(String version, String outcome, String detail, Instant reportedAt) {}

    /**
     * Everything about a host an admin needs: its listing, pause and agent, its GPUs, certificates and status history,
     * its telemetry (the latest heartbeat and the last hour), which is never used for billing, its agent's latest
     * self-test and how its last update went.
     */
    record AdminHost(
            UUID id,
            UUID ownerId,
            String name,
            String status,
            boolean online,
            HostPresence.State presence,
            @Nullable Instant connectedSince,
            @Nullable String agentVersion,
            @Nullable Integer pricePaisePerMin,
            @Nullable Long pricePerHour,
            @Nullable String currency,
            int keepFreeGb,
            @Nullable Instant pausedAt,
            @Nullable Instant pausedUntil,
            Instant createdAt,
            @Nullable Instant lastSeenAt,
            @Nullable Instant removedAt,
            List<AdminHostGpu> gpus,
            List<AdminHostCertificate> certificates,
            List<AdminHostStatusChange> statusHistory,
            HostTelemetry.Telemetry telemetry,
            @Nullable AdminSelfTest selfTest,
            @Nullable AdminUpdateResult lastUpdate,
            @Nullable AdminScore score,
            @Nullable AdminMachine machine,
            @Nullable AdminHostCheck check,
            long version) {}

    /** The list, its filters, orders and CSV (ADR 0052). */
    static final AdminListing LIST = AdminListing.of("hosts", AdminPermission.HOSTS_READ, false)
            .bulk("host", "h.id", "h.owner_user_id", "'Host ' || right(cast(h.id as text), 8)", "tag", "warn")
            .select("""
                    h.id, h.version, h.owner_user_id, h.name, h.status, h.created_at, h.last_seen_at,
                    coalesce((select array_agg(g.model order by g.model) from hosts.host_gpus g
                              where g.host_id = h.id and g.gone_at is null), '{}') as models""")
            .from("hosts.hosts h")
            .id("h.id")
            .sort("createdAt", AdminListing.Type.UUID, "h.id")
            .sort("name", AdminListing.Type.TEXT, "h.name")
            .sort("status", AdminListing.Type.TEXT, "h.status")
            .sortedBy("createdAt", true)
            .filter("query", """
                    h.name ilike '%' || cast(:query as text) || '%'
                    or h.id::text = lower(cast(:query as text))
                    or h.owner_user_id::text = lower(cast(:query as text))""")
            .filter("status", "h.status = cast(:status as text)")
            .filter("tagged", "h.id in (:tagged)")
            .csv("id", "h.id")
            .csv("ownerId", "h.owner_user_id")
            .csv("name", "h.name")
            .csv("status", "h.status")
            .csv("createdAt", "h.created_at")
            .csv("lastSeenAt", "h.last_seen_at")
            .build();

    /**
     * {@code query} is part of a host's name, or a whole host or owner id; {@code status} is pending, verified, active,
     * suspended or removed.
     */
    @RequiresPermission(AdminPermission.HOSTS_READ)
    @AdminList("hosts")
    @GetMapping
    AdminHostPage search(
            @RequestParam(required = false) @Nullable String query,
            @RequestParam(required = false) @Nullable String status,
            @RequestParam(required = false) @Nullable String tag,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        record Row(
                UUID id,
                UUID ownerId,
                String name,
                String status,
                List<String> models,
                Instant createdAt,
                @Nullable Instant lastSeenAt,
                long version) {}
        var found = LIST.page(
                jdbc,
                AdminListing.Asked.of(
                        sort,
                        "query",
                        blankToNull(query),
                        "status",
                        blankToNull(status),
                        "tagged",
                        tagged.subjects("host", tag)),
                cursor,
                limit,
                (rs, n) -> new Row(
                        rs.getObject("id", UUID.class),
                        rs.getObject("owner_user_id", UUID.class),
                        rs.getString("name"),
                        rs.getString("status"),
                        List.of((String[]) rs.getArray("models").getArray()),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("last_seen_at") == null
                                ? null
                                : rs.getTimestamp("last_seen_at").toInstant(),
                        rs.getLong("version")));
        var page = found.rows();
        var seen = presence.seen(page.stream().map(Row::id).toList());
        return new AdminHostPage(
                page.stream()
                        .map(row -> new AdminHostSummary(
                                row.id(),
                                row.ownerId(),
                                row.name(),
                                row.status(),
                                seen.connections().containsKey(row.id()),
                                seen.state(row.id()),
                                row.models(),
                                row.createdAt(),
                                row.lastSeenAt(),
                                row.version()))
                        .toList(),
                found.nextCursor());
    }

    @RequiresPermission(AdminPermission.HOSTS_READ)
    @GetMapping("/{id}")
    AdminHost get(@AuthenticationPrincipal CurrentUser admin, @PathVariable UUID id) {
        var host = find(id);
        accessLog.viewed(admin, host.ownerId(), id.toString());
        return host;
    }

    /** Activates a host whose agent has enrolled, listed and reported a GPU. */
    @RequiresPermission(value = AdminPermission.HOSTS_ACTIVATE, record = "host")
    @PostMapping("/{id}/activate")
    @ApiResponse(
            responseCode = "200",
            description = "The host, now active",
            content = @Content(schema = @Schema(implementation = AdminHost.class)))
    @ApiResponse(
            responseCode = "202",
            description = "It was suspended, so lifting that goes to another admin",
            content = @Content(schema = @Schema(implementation = Approvals.AdminApproval.class)))
    ResponseEntity<?> activate(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        var host = find(id);
        if ("suspended".equals(host.status())) {
            return approvals.submit(
                    admin,
                    REACTIVATE,
                    "host",
                    id.toString(),
                    Map.of("id", id),
                    List.of(new Approvals.ApprovalChange("status", host.status(), "active")),
                    request.reason());
        }
        refusing(() -> activation.activate(id, request.reason(), audit.admin(admin)));
        return ResponseEntity.ok(find(id));
    }

    /** Suspends a host: it gets no new work, and its agent is refused at its next connection. */
    @RequiresPermission(value = AdminPermission.HOSTS_SUSPEND, record = "host")
    @PostMapping("/{id}/suspend")
    AdminHost suspend(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        find(id);
        refusing(() -> activation.suspend(id, request.reason(), audit.admin(admin)));
        return find(id);
    }

    /** The host's newest self-test run and whether another can start (the same as the owner's page). */
    @RequiresPermission(AdminPermission.HOSTS_READ)
    @GetMapping("/{id}/self-test")
    SelfTestRuns.SelfTestStatus selfTest(@PathVariable UUID id) {
        find(id);
        return selfTests.status(id);
    }

    /** Asks the host's agent to run its full self-test now. Audited, with the admin's reason. */
    @RequiresPermission(value = AdminPermission.HOSTS_SELF_TEST, record = "host")
    @PostMapping("/{id}/self-tests")
    SelfTestRuns.SelfTestStatus runSelfTest(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        find(id);
        selfTests.start(id, SelfTestRuns.Requester.admin(admin.id(), audit.admin(admin), request.reason()));
        return selfTests.status(id);
    }

    /** Decides about a GPU speed that was held as unlikely: renters see it, or never do. */
    @RequiresPermission(value = AdminPermission.HOSTS_ACTIVATE, record = "host")
    @PostMapping("/{id}/gpu-speed")
    AdminHost gpuSpeed(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody GpuSpeedDecision request) {
        find(id);
        if (!speeds.decide(id, request.show(), request.reason().strip(), audit.admin(admin))) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "No GPU speed of this host waits for a decision.");
        }
        return find(id);
    }

    /** Revokes every certificate the host has: its agent is cut off until its owner enrols it again. */
    @RequiresPermission(value = AdminPermission.HOSTS_CERTIFICATES_REVOKE, record = "host")
    @PostMapping("/{id}/revoke-certificates")
    AdminHost revokeCertificates(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        find(id);
        refusing(() -> certificates.revokeAll(id, request.reason(), audit.admin(admin)));
        return find(id);
    }

    private AdminHost find(UUID id) {
        var host = hosts.findById(id).orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such host."));
        var price = jdbc.sql("""
                        select price_per_hour, currency from hosts.price_listings
                        where host_id = :id and workload_type = 'batch'
                        """)
                .param("id", id)
                .query((rs, n) -> new HourlyPrice(Money.of(rs.getLong("price_per_hour"), rs.getString("currency"))))
                .optional()
                .orElse(null);
        var measured = speeds.of(id).stream()
                .collect(Collectors.toMap(
                        GpuSpeeds.Speed::gpuUuid,
                        speed -> new AdminGpuSpeed(
                                speed.gflops(),
                                speed.method(),
                                speed.seconds(),
                                speed.measuredAt(),
                                speed.state(),
                                speed.why())));
        var machine = jdbc.sql("select * from hosts.machines where host_id = :id")
                .param("id", id)
                .query((rs, n) -> new AdminMachine(
                        rs.getString("cpu_name"),
                        rs.getObject("cpu_cores", Integer.class),
                        rs.getObject("memory_mb", Integer.class),
                        rs.getObject("disk_mb", Integer.class),
                        rs.getObject("job_memory_mb", Integer.class),
                        rs.getTimestamp("reported_at").toInstant()))
                .optional()
                .orElse(null);
        var gpus = jdbc.sql("select * from hosts.host_gpus where host_id = :id order by first_seen_at, gpu_uuid")
                .param("id", id)
                .query((rs, n) -> new AdminHostGpu(
                        rs.getString("gpu_uuid"),
                        rs.getString("model"),
                        rs.getInt("vram_mb"),
                        rs.getString("driver_version"),
                        rs.getTimestamp("first_seen_at").toInstant(),
                        rs.getTimestamp("last_reported_at").toInstant(),
                        instant(rs.getTimestamp("gone_at")),
                        measured.get(rs.getString("gpu_uuid"))))
                .list();
        var issued = jdbc.sql("select * from hosts.host_certificates where host_id = :id order by created_at desc")
                .param("id", id)
                .query((rs, n) -> new AdminHostCertificate(
                        rs.getBigDecimal("serial").toBigIntegerExact().toString(16),
                        rs.getTimestamp("not_before").toInstant(),
                        rs.getTimestamp("not_after").toInstant(),
                        instant(rs.getTimestamp("revoked_at")),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
        var history = jdbc.sql(
                        "select * from hosts.status_changes where host_id = :id order by created_at desc, id desc")
                .param("id", id)
                .query((rs, n) -> new AdminHostStatusChange(
                        rs.getString("from_status"),
                        rs.getString("to_status"),
                        rs.getString("reason"),
                        rs.getString("changed_by"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
        var seen = presence.seen(List.of(id));
        var connection = seen.connections().get(id);
        var selfTest = jdbc.sql("select * from hosts.self_tests where host_id = :id")
                .param("id", id)
                .query((rs, n) -> new AdminSelfTest(
                        rs.getBoolean("passed"),
                        rs.getString("distro_version"),
                        rs.getString("agent_version"),
                        json.readValue(rs.getString("checks"), SELF_TEST_CHECKS),
                        rs.getTimestamp("reported_at").toInstant()))
                .optional()
                .orElse(null);
        var lastUpdate = jdbc.sql(
                        "select * from hosts.update_results where host_id = :id order by reported_at desc limit 1")
                .param("id", id)
                .query((rs, n) -> new AdminUpdateResult(
                        rs.getString("version"),
                        rs.getString("outcome"),
                        rs.getString("detail"),
                        rs.getTimestamp("reported_at").toInstant()))
                .optional()
                .orElse(null);
        var check = jdbc.sql("select state, since from hosts.host_checks where host_id = :id")
                .param("id", id)
                .query((rs, n) -> new AdminHostCheck(
                        rs.getString("state"), rs.getTimestamp("since").toInstant()))
                .optional()
                .orElse(null);
        return new AdminHost(
                host.id(),
                host.ownerUserId(),
                host.name(),
                host.status(),
                connection != null,
                seen.state(id),
                connection == null ? null : connection.since(),
                host.agentVersion(),
                price == null ? null : price.perMinuteRoundedUp(),
                price == null ? null : price.perHour().minorUnits(),
                price == null ? null : price.currency().getCurrencyCode(),
                host.keepFreeGb(),
                host.pausedAt(),
                host.pausedUntil(),
                host.createdAt(),
                host.lastSeenAt(),
                host.removedAt(),
                gpus,
                issued,
                history,
                telemetry.of(id),
                selfTest,
                lastUpdate,
                score(id),
                machine,
                check,
                host.version());
    }

    private @Nullable AdminScore score(UUID id) {
        var stored = scores.stored(List.of(id)).get(id);
        if (stored == null) {
            return null;
        }
        var b = stored.breakdown();
        return new AdminScore(
                b.reliability(),
                stored.bandwidth(),
                b.sessionScore(),
                b.selfTestScore(),
                b.ratingScore(),
                b.penalty(),
                b.sessionsFinished(),
                b.sessionsLost(),
                b.selfTestsPassed(),
                b.selfTestsFailed(),
                b.reportsUpheld(),
                b.flags(),
                stored.speedKbps(),
                b.label().name().toLowerCase(java.util.Locale.ROOT),
                stored.computedAt());
    }

    private static void refusing(Supplier<?> action) {
        try {
            action.get();
        } catch (HostActivation.Refused e) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, e.getMessage());
        } catch (HostCertificateService.Refused e) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, e.getMessage());
        }
    }

    private static @Nullable Instant instant(java.sql.@Nullable Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
