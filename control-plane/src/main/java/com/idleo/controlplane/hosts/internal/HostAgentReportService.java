package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.hosts.HostAgentReports;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records what agents report about their machines. See {@link HostAgentReports}. A passed self-test activates a
 * pending host only with {@code hosts.auto-activate} on, through {@link HostActivation}, the admin console's Approve;
 * during the invite-only pilot it is off, and the admin console shows the self-test beside Approve.
 */
@Service
class HostAgentReportService implements HostAgentReports {

    private static final Logger log = LoggerFactory.getLogger(HostAgentReportService.class);
    static final Duration SEEN_WRITE_INTERVAL = Duration.ofMinutes(1);
    static final String SELF_TEST_PASSED = "its self-test passed";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final HostActivation activation;
    private final HostLinkProperties settings;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HostMetrics metrics;
    private final SelfTestRuns runs;
    private final IdGenerator ids;
    private final HostScoreService scores;
    private final GpuSpeeds gpuSpeeds;
    private final GpuHealthChecks healthChecks;

    HostAgentReportService(
            JdbcClient jdbc,
            Clock clock,
            HostActivation activation,
            HostLinkProperties settings,
            HostMetrics metrics,
            SelfTestRuns runs,
            IdGenerator ids,
            HostScoreService scores,
            GpuSpeeds gpuSpeeds,
            GpuHealthChecks healthChecks) {
        this.healthChecks = healthChecks;
        this.gpuSpeeds = gpuSpeeds;
        this.scores = scores;
        this.metrics = metrics;
        this.runs = runs;
        this.ids = ids;
        this.jdbc = jdbc;
        this.clock = clock;
        this.activation = activation;
        this.settings = settings;
    }

    @Override
    public boolean isTestMachine(UUID hostId) {
        return jdbc.sql("select exists (select 1 from hosts.hosts where id = :hostId and test_renter_id is not null)")
                .param("hostId", hostId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void recordSelfTest(UUID hostId, SelfTest selfTest) {
        var now = Timestamp.from(Instant.now(clock));
        jdbc.sql("""
                        insert into hosts.self_tests
                            (host_id, passed, distro_version, agent_version, checks, reported_at,
                             upload_kbps, upload_cap_kbps, download_kbps, other_linux_apps)
                        values (:hostId, :passed, :distro, (select agent_version from hosts.hosts where id = :hostId),
                                cast(:checks as jsonb), :now, :upload, :cap, :download, :linux)
                        on conflict (host_id) do update
                        set passed = excluded.passed, distro_version = excluded.distro_version,
                            agent_version = excluded.agent_version, checks = excluded.checks,
                            reported_at = excluded.reported_at,
                            upload_kbps = coalesce(excluded.upload_kbps, hosts.self_tests.upload_kbps),
                            upload_cap_kbps = coalesce(excluded.upload_cap_kbps, hosts.self_tests.upload_cap_kbps),
                            download_kbps = coalesce(excluded.download_kbps, hosts.self_tests.download_kbps),
                            other_linux_apps = coalesce(excluded.other_linux_apps, hosts.self_tests.other_linux_apps)
                        """)
                .param("hostId", hostId)
                .param("passed", selfTest.passed())
                .param("distro", selfTest.distroVersion())
                .param("checks", json.writeValueAsString(selfTest.checks()))
                .param("now", now)
                // Nothing measured is null, and a later self-test that measured nothing keeps what was known.
                .param("upload", selfTest.uploadKbps() > 0 ? selfTest.uploadKbps() : null)
                .param("cap", selfTest.uploadCapKbps() > 0 ? selfTest.uploadCapKbps() : null)
                .param("download", selfTest.downloadKbps() > 0 ? selfTest.downloadKbps() : null)
                .param("linux", selfTest.otherLinuxApps())
                .update();
        // The pass rate of the last days is part of the host score; hosts.self_tests keeps only the latest self-test.
        jdbc.sql("""
                        insert into hosts.self_test_results (id, host_id, passed, reported_at)
                        values (:id, :hostId, :passed, :now)
                        """)
                .param("id", ids.newId())
                .param("hostId", hostId)
                .param("passed", selfTest.passed())
                .param("now", now)
                .update();
        if (selfTest.runId() != null) {
            runs.finished(hostId, selfTest.runId(), selfTest.passed(), selfTest.checks());
        }
        if (selfTest.gpuSpeed() != null) {
            gpuSpeeds.measured(hostId, selfTest.gpuSpeed());
        }
        scores.refresh(hostId);
        metrics.selfTest(selfTest);
        if (!selfTest.passed() || !settings.autoActivate()) {
            return;
        }
        var status = jdbc.sql("select status from hosts.hosts where id = :hostId")
                .param("hostId", hostId)
                .query(String.class)
                .optional();
        if (status.isPresent() && status.get().equals(HostStatus.PENDING.dbValue())) {
            try {
                activation.activate(hostId, SELF_TEST_PASSED, AuditTrail.Actor.system("self-test"));
                log.info("Host {} activated: {}", hostId, SELF_TEST_PASSED);
            } catch (HostActivation.Refused refused) {
                log.warn("Host {} passed its self-test but can't be activated: {}", hostId, refused.getMessage());
            }
        }
    }

    @Override
    public void recordSelfTestProgress(
            UUID hostId, UUID runId, HostAgentReports.@Nullable SelfTestCheck check, @Nullable String refused) {
        runs.progress(hostId, runId, check, refused);
    }

    @Override
    public void recordGpuHealth(UUID hostId, GpuHealth health) {
        healthChecks.record(hostId, health);
    }

    @Override
    public void recordUpdateResult(UUID hostId, String version, UpdateOutcome outcome, String detail) {
        jdbc.sql("""
                        insert into hosts.update_results (host_id, version, outcome, detail, reported_at)
                        values (:hostId, :version, :outcome, :detail, :now)
                        on conflict (host_id, version) do update
                        set outcome = excluded.outcome, detail = excluded.detail, reported_at = excluded.reported_at
                        """)
                .param("hostId", hostId)
                .param("version", version)
                .param("outcome", outcome.name().toLowerCase(Locale.ROOT))
                .param("detail", detail)
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
        metrics.updateResult(version, outcome);
    }

    @Override
    @Transactional
    public void recordHello(UUID hostId, AgentHello hello) {
        var now = Timestamp.from(Instant.now(clock));
        jdbc.sql("""
                        update hosts.hosts set os = :os, agent_version = :agentVersion, last_seen_at = :now,
                            blocklist_version = nullif(:blocklist, '')
                        where id = :hostId
                        """)
                .param("blocklist", hello.blocklistVersion())
                .param("os", hello.os())
                .param("agentVersion", hello.agentVersion())
                .param("now", now)
                .param("hostId", hostId)
                .update();
        recordMachine(hostId, hello.machine(), now);
        for (var gpu : hello.gpus()) {
            jdbc.sql("""
                            insert into hosts.host_gpus
                                (host_id, gpu_uuid, model, vram_mb, driver_version, cuda_driver_version,
                                 compute_capability, first_seen_at, last_reported_at, gone_at)
                            values (:hostId, :uuid, :model, :vramMb, :driver, :cuda, :capability, :now, :now, null)
                            on conflict (host_id, gpu_uuid) do update
                            set model = excluded.model, vram_mb = excluded.vram_mb,
                                driver_version = excluded.driver_version,
                                cuda_driver_version = excluded.cuda_driver_version,
                                compute_capability = excluded.compute_capability,
                                last_reported_at = excluded.last_reported_at, gone_at = null
                            """)
                    .param("hostId", hostId)
                    .param("uuid", gpu.uuid())
                    .param("model", gpu.model())
                    .param("vramMb", gpu.vramMb())
                    .param("driver", gpu.driverVersion())
                    .param("cuda", gpu.cudaDriverVersion())
                    .param("capability", gpu.computeCapability())
                    .param("now", now)
                    .update();
        }
        jdbc.sql("""
                        update hosts.host_gpus set gone_at = :now
                        where host_id = :hostId and gone_at is null and gpu_uuid <> all (:reported)
                        """)
                .param("now", now)
                .param("hostId", hostId)
                .param("reported", hello.gpus().stream().map(ReportedGpu::uuid).toArray(String[]::new))
                .update();
    }

    /** What it said last; an app that says nothing about it (one rolled back) leaves nothing old standing. */
    private void recordMachine(UUID hostId, HostAgentReports.@Nullable Machine machine, Timestamp now) {
        if (machine == null) {
            jdbc.sql("delete from hosts.machines where host_id = :hostId")
                    .param("hostId", hostId)
                    .update();
            return;
        }
        jdbc.sql("""
                        insert into hosts.machines
                            (host_id, cpu_name, cpu_cores, memory_mb, disk_mb, job_memory_mb, takes_secrets,
                             linux_memory_mb, disk_limit_gb, takes_pieces, reported_at)
                        values (:hostId, :cpu, :cores, :memory, :disk, :jobMemory, :takesSecrets, :linuxMemory,
                             :diskLimit, :takesPieces, :now)
                        on conflict (host_id) do update
                        set cpu_name = excluded.cpu_name, cpu_cores = excluded.cpu_cores, memory_mb = excluded.memory_mb,
                            disk_mb = excluded.disk_mb, job_memory_mb = excluded.job_memory_mb,
                            takes_secrets = excluded.takes_secrets,
                            linux_memory_mb = excluded.linux_memory_mb, disk_limit_gb = excluded.disk_limit_gb,
                            takes_pieces = excluded.takes_pieces,
                            reported_at = excluded.reported_at
                        """)
                .param("hostId", hostId)
                .param("cpu", machine.cpuName())
                .param("cores", machine.cpuCores())
                .param("memory", machine.memoryMb())
                .param("disk", machine.diskMb())
                .param("jobMemory", machine.jobMemoryMb())
                .param("takesSecrets", machine.takesSecrets())
                .param("linuxMemory", machine.linuxMemoryMb())
                .param("diskLimit", machine.diskLimitGb())
                .param("takesPieces", machine.takesPieces())
                .param("now", now)
                .update();
    }

    @Override
    public void recordMachine(UUID hostId, HostAgentReports.Machine machine) {
        recordMachine(hostId, machine, Timestamp.from(Instant.now(clock)));
    }

    @Override
    public boolean recordSeen(UUID hostId) {
        var now = Instant.now(clock);
        jdbc.sql("""
                        update hosts.hosts set last_seen_at = :now
                        where id = :hostId and (last_seen_at is null or last_seen_at <= :cutoff)
                        """)
                .param("now", Timestamp.from(now))
                .param("cutoff", Timestamp.from(now.minus(SEEN_WRITE_INTERVAL)))
                .param("hostId", hostId)
                .update();
        return !jdbc.sql("""
                        select exists (select 1 from hosts.hosts where id = :hostId and status = 'removed')
                            or not exists (select 1 from hosts.host_certificates
                                           where host_id = :hostId and revoked_at is null)
                        """).param("hostId", hostId).query(Boolean.class).single();
    }
}
