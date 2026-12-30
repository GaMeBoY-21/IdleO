package com.idleo.controlplane.agentgateway.internal;

import com.idleo.controlplane.SemanticVersion;
import com.idleo.controlplane.hosts.HostAgentReports;
import com.idleo.controlplane.hosts.HostAgentReports.AgentHello;
import com.idleo.controlplane.hosts.HostAgentReports.ReportedGpu;
import com.idleo.controlplane.hosts.HostAgentReports.SelfTest;
import com.idleo.controlplane.hosts.HostAgentReports.SelfTestCheck;
import com.idleo.controlplane.hosts.HostAgentReports.UpdateOutcome;
import gpu.agent.v1.AgentGateway.Hello;
import gpu.agent.v1.Host.GpuHealthReport;
import gpu.agent.v1.Host.SelfTestProgress;
import gpu.agent.v1.Host.SelfTestReport;
import gpu.agent.v1.Host.UpdateResult;
import gpu.agent.v1.Session.SessionState;
import gpu.agent.v1.Session.SessionStatus;
import gpu.agent.v1.Session.UsageReport;
import gpu.agent.v1.Telemetry.GpuTelemetry;
import gpu.agent.v1.Telemetry.Heartbeat;
import gpu.agent.v1.Telemetry.MachineInfo;
import gpu.agent.v1.Telemetry.OperatingSystem;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/** Validation of agent messages, following the proto comments ("Empty is invalid…"). */
final class AgentMessages {

    /** The uuid prefix of the agent's invented GPUs (`--fake-gpu`), for development only. */
    static final String FAKE_GPU_PREFIX = "GPU-00000000-fake";

    /** The longest processor name kept, and the most cores, memory and disk (16 TB) a laptop is believed to have. */
    private static final int MAX_CPU_NAME = 100;

    private static final int MAX_CPU_CORES = 512;
    private static final int MAX_MACHINE_MB = 16_000_000;
    private static final int MAX_DISK_LIMIT_GB = 100_000;
    /** A speed measured for less than this says nothing about a laptop once it's hot (ADR 0087). */
    private static final int LEAST_SPEED_SECONDS = 60;

    private static final int MAX_SPEED_METHOD = 1_000;
    private static final int MOST_GFLOPS = 100_000_000;

    private AgentMessages() {}

    /** A Hello that passed validation, ready to record. */
    record ValidHello(AgentHello hello, SemanticVersion version, Set<String> gpuUuids) {}

    /** The validated Hello, or the reason it's invalid. */
    sealed interface HelloResult {
        record Valid(ValidHello hello) implements HelloResult {}

        record Invalid(String reason) implements HelloResult {}
    }

    /**
     * Validates a Hello. Unless {@code allowDevelopmentHosts}, a Mac or a fake GPU is refused: neither can
     * ever be rented out. A fake GPU is also let in on our own test machine (ADR 0069), which {@code testMachine} says when
     * asked: it's asked only of a host that reports one.
     */
    static HelloResult validate(Hello hello, boolean allowDevelopmentHosts, BooleanSupplier testMachine) {
        var version = SemanticVersion.parse(hello.getAgentVersion());
        if (version.isEmpty()) {
            return new HelloResult.Invalid("agent_version must be a semantic version");
        }
        var os = osName(hello.getOs());
        if (os == null) {
            return new HelloResult.Invalid("os must be set");
        }
        if (hello.getOs() == OperatingSystem.OPERATING_SYSTEM_MACOS && !allowDevelopmentHosts) {
            return new HelloResult.Invalid("macOS hosts are for development only");
        }
        if (hello.getGpusCount() == 0) {
            return new HelloResult.Invalid("at least one GPU is required");
        }
        if (hello.hasFreeDiskMb() && hello.getFreeDiskMb() < 0) {
            return new HelloResult.Invalid("free_disk_mb can't be below zero");
        }
        var uuids = new HashSet<String>();
        var gpus = new ArrayList<ReportedGpu>();
        for (var gpu : hello.getGpusList()) {
            if (gpu.getUuid().isBlank()) {
                return new HelloResult.Invalid("every GPU needs a uuid");
            }
            if (gpu.getVramMb() <= 0) {
                return new HelloResult.Invalid("every GPU needs vram_mb above zero");
            }
            if (!uuids.add(gpu.getUuid())) {
                return new HelloResult.Invalid("a GPU uuid appears twice");
            }
            if (gpu.getUuid().startsWith(FAKE_GPU_PREFIX) && !allowDevelopmentHosts && !testMachine.getAsBoolean()) {
                return new HelloResult.Invalid("fake GPUs are for development only");
            }
            gpus.add(new ReportedGpu(
                    gpu.getUuid(),
                    gpu.getName(),
                    gpu.getVramMb(),
                    blankToNull(gpu.getDriverVersion()),
                    blankToNull(gpu.getCudaDriverVersion()),
                    blankToNull(gpu.getComputeCapability())));
        }
        return new HelloResult.Valid(new ValidHello(
                new AgentHello(
                        os,
                        hello.getAgentVersion(),
                        gpus,
                        hello.getBlocklistVersion(),
                        hello.hasMachine() ? machine(hello.getMachine()) : null),
                version.get(),
                Set.copyOf(uuids)));
    }

    /** What a laptop says about itself; a figure it couldn't read, or one no laptop has, is "Not reported". */
    static HostAgentReports.Machine machine(MachineInfo machine) {
        var cpu = machine.getCpuName().strip();
        return new HostAgentReports.Machine(
                cpu.isEmpty() ? null : cpu.substring(0, Math.min(cpu.length(), MAX_CPU_NAME)),
                within(machine.getCpuCores(), MAX_CPU_CORES),
                within(machine.getMemoryMb(), MAX_MACHINE_MB),
                within(machine.getDiskMb(), MAX_MACHINE_MB),
                within(machine.getJobMemoryMb(), MAX_MACHINE_MB),
                machine.getTakesJobSecrets(),
                within(machine.getLinuxMemoryMb(), MAX_MACHINE_MB),
                within(machine.getDiskLimitGb(), MAX_DISK_LIMIT_GB),
                machine.getTakesInputPieces());
    }

    private static @Nullable Integer within(int value, int most) {
        return value > 0 && value <= most ? value : null;
    }

    /** The measured speed, or null for a self-test without one, and for one that says nothing usable. */
    private static HostAgentReports.@Nullable GpuSpeed speed(SelfTestReport report) {
        if (!report.hasGpuSpeed()) {
            return null;
        }
        var speed = report.getGpuSpeed();
        return speed.getGpuUuid().isBlank()
                        || speed.getGpuUuid().length() > 100
                        || speed.getGflops() <= 0
                        || speed.getMethod() <= 0
                        || speed.getMethod() > MAX_SPEED_METHOD
                        || speed.getSeconds() < LEAST_SPEED_SECONDS
                ? null
                : new HostAgentReports.GpuSpeed(
                        speed.getGpuUuid(), speed.getGflops(), speed.getMethod(), speed.getSeconds());
    }

    /** A health measurement, or null for one that says nothing usable. */
    static HostAgentReports.@Nullable GpuHealth health(GpuHealthReport report) {
        boolean usable = !report.getGpuUuid().isBlank()
                && report.getGpuUuid().length() <= 100
                && report.getMethod() > 0
                && report.getMethod() <= MAX_SPEED_METHOD
                && report.getSeconds() >= 0
                && inRange(report.getFirstMinuteGflops(), 0, MOST_GFLOPS)
                && inRange(report.getSteadyGflops(), 0, MOST_GFLOPS)
                && inRange(report.getStartTempC(), 0, 200)
                && inRange(report.getMaxTempC(), 0, 200)
                && inRange(report.getFirstClockMhz(), 0, 10_000)
                && inRange(report.getSteadyClockMhz(), 0, 10_000)
                && report.getDriverVersion().length() <= 40;
        if (!usable) {
            return null;
        }
        var slowed = java.util.EnumSet.noneOf(HostAgentReports.Slowdown.class);
        for (var cause : report.getSlowedByList()) {
            switch (cause) {
                case SLOWDOWN_CAUSE_HEAT -> slowed.add(HostAgentReports.Slowdown.HEAT);
                case SLOWDOWN_CAUSE_POWER_LIMIT -> slowed.add(HostAgentReports.Slowdown.POWER_LIMIT);
                case SLOWDOWN_CAUSE_BATTERY -> slowed.add(HostAgentReports.Slowdown.BATTERY);
                case SLOWDOWN_CAUSE_OTHER_PROGRAM -> slowed.add(HostAgentReports.Slowdown.OTHER_PROGRAM);
                default -> {
                    // A cause added later says nothing to this release.
                }
            }
        }
        return new HostAgentReports.GpuHealth(
                report.getGpuUuid(),
                report.getFirstMinuteGflops(),
                report.getSteadyGflops(),
                report.getMethod(),
                report.getSeconds(),
                report.getStartTempC(),
                report.getMaxTempC(),
                report.getFirstClockMhz(),
                report.getSteadyClockMhz(),
                report.hasPowerW() ? watts(report.getPowerW()) : null,
                report.hasPowerLimitW() ? watts(report.getPowerLimitW()) : null,
                report.hasDefaultPowerLimitW() ? watts(report.getDefaultPowerLimitW()) : null,
                slowed,
                report.getDriverVersion());
    }

    private static boolean inRange(int value, int least, int most) {
        return value >= least && value <= most;
    }

    private static @Nullable Integer watts(int value) {
        return inRange(value, 1, 2_000) ? value : null;
    }

    /** The names of the laptop's failing checks: short words only, and no more of them than it has checks. */
    static java.util.List<String> failedChecks(Heartbeat heartbeat) {
        return heartbeat.getFailedChecksList().stream()
                .filter(name -> name.matches("[a-z0-9_]{1,40}"))
                .distinct()
                .limit(40)
                .toList();
    }

    /** Why a heartbeat is invalid, or empty if it is valid for a host with these GPUs. */
    static Optional<String> invalidHeartbeat(Heartbeat heartbeat, Set<String> reportedGpus) {
        if (heartbeat.getNetUpKbps() < 0) {
            return Optional.of("net_up_kbps_out_of_range");
        }
        if (heartbeat.hasFreeDiskMb() && heartbeat.getFreeDiskMb() < 0) {
            return Optional.of("free_disk_out_of_range");
        }
        for (GpuTelemetry gpu : heartbeat.getGpusList()) {
            if (!reportedGpus.contains(gpu.getUuid())) {
                return Optional.of("unknown_gpu");
            }
            if (gpu.getTempC() < 0 || gpu.getTempC() > 150) {
                return Optional.of("temperature_out_of_range");
            }
            if (gpu.getUtilPct() < 0 || gpu.getUtilPct() > 100) {
                return Optional.of("utilisation_out_of_range");
            }
            if (gpu.getVramUsedMb() < 0) {
                return Optional.of("vram_out_of_range");
            }
            if (gpu.hasPowerW() && gpu.getPowerW() < 0) {
                return Optional.of("power_out_of_range");
            }
        }
        for (var session : heartbeat.getSessionsList()) {
            if (!isUuid(session.getSessionId()) || session.getAttempt() < 1) {
                return Optional.of("invalid_running_session");
            }
            if (session.getLatestLogSeq() < 0) {
                return Optional.of("log_seq_out_of_range");
            }
        }
        return Optional.empty();
    }

    private static final java.util.regex.Pattern IMAGE_DIGEST = java.util.regex.Pattern.compile("sha256:[0-9a-f]{64}");
    /** The most cached images a heartbeat is believed to list; the catalog has a handful. */
    static final int MAX_CACHED_IMAGES = 64;

    /**
     * The digests a heartbeat says are on the machine. An entry that isn't a digest, or past the first {@link
     * #MAX_CACHED_IMAGES}, is dropped rather than failing the heartbeat, which also keeps the host alive.
     */
    static java.util.List<String> cachedImages(Heartbeat heartbeat) {
        return heartbeat.getCachedImagesList().stream()
                .filter(image -> IMAGE_DIGEST.matcher(image).matches())
                .distinct()
                .limit(MAX_CACHED_IMAGES)
                .toList();
    }

    /** Why a SessionStatus breaks the protocol, or empty if it's well formed. */
    static Optional<String> invalidSessionStatus(SessionStatus status) {
        try {
            java.util.UUID.fromString(status.getSessionId());
        } catch (IllegalArgumentException e) {
            return Optional.of("session_id must be a UUID");
        }
        if (status.getAttempt() <= 0) {
            return Optional.of("attempt must be above zero");
        }
        if (status.getState() == SessionState.SESSION_STATE_UNSPECIFIED
                || status.getState() == SessionState.UNRECOGNIZED) {
            return Optional.of("state must be set");
        }
        if (status.getLatestCheckpointSeq() < 0) {
            return Optional.of("latest_checkpoint_seq must not be negative");
        }
        if (status.getLatestLogSeq() < 0) {
            return Optional.of("latest_log_seq must not be negative");
        }
        return Optional.empty();
    }

    /**
     * Why a UsageReport can't even name its minute, or empty. Values out of range are the metering
     * module's to judge: it acks and drops them with a counted reason.
     */
    static Optional<String> invalidUsageReport(UsageReport report) {
        try {
            java.util.UUID.fromString(report.getSessionId());
        } catch (IllegalArgumentException e) {
            return Optional.of("session_id must be a UUID");
        }
        if (report.getAttempt() <= 0) {
            return Optional.of("attempt must be above zero");
        }
        if (!report.hasMinuteIndex()) {
            return Optional.of("minute_index must be set");
        }
        return Optional.empty();
    }

    /** Why an AbuseSignal breaks the protocol (ADR 0038), or empty if it doesn't. */
    static Optional<String> invalidAbuseSignal(gpu.agent.v1.Session.AbuseSignal signal) {
        try {
            java.util.UUID.fromString(signal.getSessionId());
        } catch (IllegalArgumentException e) {
            return Optional.of("session_id must be a UUID");
        }
        if (signal.getAttempt() <= 0) {
            return Optional.of("attempt must be above zero");
        }
        switch (signal.getKind()) {
            case KIND_PROCESS_NAME, KIND_PROCESS_HASH, KIND_POOL_LOOKUP, KIND_CONNECTION_DROPS -> {}
            default -> {
                return Optional.of("kind must be one the control plane knows");
            }
        }
        if (signal.getDetail().length() > 200) {
            return Optional.of("detail is over 200 characters");
        }
        if (!signal.getSha256().isEmpty() && !signal.getSha256().matches("[0-9a-f]{64}")) {
            return Optional.of("sha256 must be 64 lower-case hex digits");
        }
        if (signal.getCount() < 0) {
            return Optional.of("count can't be negative");
        }
        return Optional.empty();
    }

    private static @Nullable String osName(OperatingSystem os) {
        return switch (os) {
            case OPERATING_SYSTEM_WINDOWS, OPERATING_SYSTEM_LINUX, OPERATING_SYSTEM_MACOS ->
                os.name().substring("OPERATING_SYSTEM_".length()).toLowerCase(Locale.ROOT);
            default -> null;
        };
    }

    private static @Nullable String blankToNull(String value) {
        return value.isBlank() ? null : value;
    }

    private static boolean isUuid(String value) {
        try {
            UUID.fromString(value);
            return value.length() == 36;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** The most checks one self-test may carry, and the longest detail kept for each. */
    static final int MAX_SELF_TEST_CHECKS = 32;

    static final int MAX_DETAIL = 300;
    /** The fastest upload a self-test may report, in kbit/s: 100 Gbit/s. */
    static final int MAX_KBPS = 100_000_000;
    /** The most other Linux distributions a self-test may count. */
    static final int MAX_OTHER_LINUX_APPS = 1_000;

    /** A self-test ready to record, or the reason it's invalid. */
    sealed interface SelfTestResult {
        record Valid(SelfTest selfTest) implements SelfTestResult {}

        record Invalid(String reason) implements SelfTestResult {}
    }

    /** Validates a SelfTestReport: at most 32 checks, each named; long details are cut, never refused. */
    static SelfTestResult validate(SelfTestReport report) {
        if (report.getChecksCount() > MAX_SELF_TEST_CHECKS) {
            return new SelfTestResult.Invalid("more than " + MAX_SELF_TEST_CHECKS + " checks");
        }
        var checks = new ArrayList<SelfTestCheck>();
        for (var check : report.getChecksList()) {
            if (check.getName().isBlank() || check.getName().length() > 60) {
                return new SelfTestResult.Invalid("every check needs a name of at most 60 characters");
            }
            long tookMs = check.hasTook()
                    ? Math.max(
                            0,
                            check.getTook().getSeconds() * 1000
                                    + check.getTook().getNanos() / 1_000_000)
                    : 0;
            checks.add(new SelfTestCheck(check.getName(), check.getPassed(), cut(check.getDetail()), tookMs));
        }
        if (report.getPassed() && checks.stream().anyMatch(check -> !check.passed())) {
            return new SelfTestResult.Invalid("passed is true but a check failed");
        }
        if (report.getUploadKbps() > MAX_KBPS
                || report.getUploadCapKbps() > MAX_KBPS
                || report.getDownloadKbps() > MAX_KBPS
                || report.getUploadKbps() < 0
                || report.getUploadCapKbps() < 0
                || report.getDownloadKbps() < 0) {
            return new SelfTestResult.Invalid("a speed over " + MAX_KBPS + " kbit/s");
        }
        if (report.getOtherLinuxApps() < 0 || report.getOtherLinuxApps() > MAX_OTHER_LINUX_APPS) {
            return new SelfTestResult.Invalid("more than " + MAX_OTHER_LINUX_APPS + " other Linux apps");
        }
        UUID runId = null;
        if (!report.getRunId().isEmpty()) {
            runId = uuid(report.getRunId());
            if (runId == null) {
                return new SelfTestResult.Invalid("run_id isn't a UUID");
            }
        }
        return new SelfTestResult.Valid(new SelfTest(
                report.getPassed(),
                cut(report.getDistroVersion()),
                checks,
                report.getUploadKbps(),
                report.getUploadCapKbps(),
                report.getDownloadKbps(),
                runId,
                report.hasOtherLinuxApps() ? report.getOtherLinuxApps() : null,
                speed(report)));
    }

    /** A requested self-test's progress, or why it isn't valid. */
    sealed interface ProgressResult {
        record Valid(
                UUID runId,
                @Nullable SelfTestCheck check,
                @Nullable String refused) implements ProgressResult {}

        record Invalid(String reason) implements ProgressResult {}
    }

    static ProgressResult validate(SelfTestProgress progress) {
        var runId = uuid(progress.getRunId());
        if (runId == null) {
            return new ProgressResult.Invalid("run_id isn't a UUID");
        }
        if (progress.hasCheck() == !progress.getRefused().isEmpty()) {
            return new ProgressResult.Invalid("exactly one of check and refused");
        }
        if (!progress.getRefused().isEmpty()) {
            return new ProgressResult.Valid(runId, null, cut(progress.getRefused()));
        }
        var check = progress.getCheck();
        if (check.getName().isBlank() || check.getName().length() > 60) {
            return new ProgressResult.Invalid("a check needs a name of at most 60 characters");
        }
        long tookMs = check.hasTook()
                ? Math.max(
                        0, check.getTook().getSeconds() * 1000 + check.getTook().getNanos() / 1_000_000)
                : 0;
        return new ProgressResult.Valid(
                runId, new SelfTestCheck(check.getName(), check.getPassed(), cut(check.getDetail()), tookMs), null);
    }

    private static @Nullable UUID uuid(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The outcome of a valid UpdateResult, or empty if it's invalid. */
    static Optional<UpdateOutcome> outcome(UpdateResult result) {
        if (SemanticVersion.parse(result.getVersion()).isEmpty()) {
            return Optional.empty();
        }
        return switch (result.getOutcome()) {
            case OUTCOME_INSTALLED -> Optional.of(UpdateOutcome.INSTALLED);
            case OUTCOME_ROLLED_BACK -> Optional.of(UpdateOutcome.ROLLED_BACK);
            case OUTCOME_FAILED_VERIFY -> Optional.of(UpdateOutcome.FAILED_VERIFY);
            case OUTCOME_FAILED_DOWNLOAD -> Optional.of(UpdateOutcome.FAILED_DOWNLOAD);
            default -> Optional.empty();
        };
    }

    static String cut(String text) {
        var strip = text.strip();
        return strip.length() <= MAX_DETAIL ? strip : strip.substring(0, MAX_DETAIL);
    }
}
