package com.idleo.controlplane.hosts;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What a host's agent reports about the machine, recorded by the hosts module (ADR 0011). The agent
 * gateway validates the protocol messages and calls this; it never touches hosts tables.
 */
public interface HostAgentReports {

    /**
     * Records a Hello: the host's OS and agent version, and its GPUs, upserted by GPU uuid. A GPU
     * the host reported before but not this time is marked gone, not deleted.
     */
    void recordHello(UUID hostId, AgentHello hello);

    /** What a connected app says of its laptop when it changed after its Hello. */
    void recordMachine(UUID hostId, Machine machine);

    /**
     * Whether the host is our own test machine (ADR 0069), the one kind that may connect with a simulated GPU to a control
     * plane that isn't a development one: only the account it was marked for is ever offered it.
     */
    boolean isTestMachine(UUID hostId);

    /**
     * Records that the host's agent was seen now. Writes at most once a minute per host. Returns false when the
     * owner has removed the host (ADR 0023) or an admin has revoked its certificates (ADR 0027), so a stream held by
     * another instance closes within a minute.
     */
    boolean recordSeen(UUID hostId);

    /**
     * Records the host's latest self-test, replacing the last. With {@code hosts.auto-activate} on, a pending host
     * whose self-test passed is activated, through the same service as the admin console's Approve.
     */
    void recordSelfTest(UUID hostId, SelfTest selfTest);

    /**
     * Records that a requested self-test ({@code runId}, from {@link HostSelfTests}) has finished one more check, or
     * that the agent refused it ({@code refused} is its code). Ignored for a run that isn't this host's, or is over.
     */
    void recordSelfTestProgress(UUID hostId, UUID runId, @Nullable SelfTestCheck check, @Nullable String refused);

    /** Keeps a health measurement of one of the host's GPUs and decides what it says (ADR 0107). */
    void recordGpuHealth(UUID hostId, GpuHealth health);

    /** What slowed a GPU, as its driver said. */
    enum Slowdown {
        HEAT,
        POWER_LIMIT,
        BATTERY,
        OTHER_PROGRAM
    }

    /**
     * One health measurement: ten minutes of work, or as far as the owner's temperature limit let it go (then {@code
     * steadyGflops} is 0). Speeds are billions of 32-bit calculations a second, clocks MHz, powers watts.
     */
    record GpuHealth(
            String gpuUuid,
            int firstMinuteGflops,
            int steadyGflops,
            int method,
            int seconds,
            int startTempC,
            int maxTempC,
            int firstClockMhz,
            int steadyClockMhz,
            @Nullable Integer powerW,
            @Nullable Integer powerLimitW,
            @Nullable Integer defaultPowerLimitW,
            java.util.Set<Slowdown> slowedBy,
            String driverVersion) {

        public GpuHealth {
            slowedBy = java.util.Set.copyOf(slowedBy);
        }
    }

    /** Records how an update went, the latest per version; a version rolled back is never offered to the host again. */
    void recordUpdateResult(UUID hostId, String version, UpdateOutcome outcome, String detail);

    /**
     * A self-test: every check that ran, whether all passed, and the distro's version (empty without one); {@code downloadKbps}
     * is how fast the machine downloaded in the same check, {@code runId} the requested run it answers, if any; {@code
     * uploadKbps} is how fast the machine uploaded to our storage and {@code uploadCapKbps} the most a job may upload at
     * once on it (ADR 0038), both in kbit/s and 0 when this self-test didn't measure the speed; {@code otherLinuxApps} is how
     * many other Linux distributions share its one kernel with ours (ADR 0081), empty from an agent that doesn't count them;
     * {@code gpuSpeed} is how fast its GPU calculates (ADR 0087), null when this self-test didn't measure it.
     */
    record SelfTest(
            boolean passed,
            String distroVersion,
            List<SelfTestCheck> checks,
            int uploadKbps,
            int uploadCapKbps,
            int downloadKbps,
            @Nullable UUID runId,
            @Nullable Integer otherLinuxApps,
            @Nullable GpuSpeed gpuSpeed) {

        public SelfTest {
            checks = List.copyOf(checks);
        }

        /** A self-test the agent ran on its own that measured an upload speed and no download speed. */
        public SelfTest(
                boolean passed, String distroVersion, List<SelfTestCheck> checks, int uploadKbps, int uploadCapKbps) {
            this(passed, distroVersion, checks, uploadKbps, uploadCapKbps, 0, null, null, null);
        }

        /** A self-test that measured no speed. */
        public SelfTest(boolean passed, String distroVersion, List<SelfTestCheck> checks) {
            this(passed, distroVersion, checks, 0, 0);
        }
    }

    /**
     * How fast one GPU calculated for {@code seconds} (ADR 0087): {@code gflops} billion 32-bit calculations a second, by the
     * agent's {@code method}. Two results compare only within one method.
     */
    record GpuSpeed(String gpuUuid, int gflops, int method, int seconds) {}

    /** One check of a self-test. */
    record SelfTestCheck(String name, boolean passed, String detail, long tookMs) {}

    /** How an offered update ended. */
    enum UpdateOutcome {
        INSTALLED,
        ROLLED_BACK,
        FAILED_VERIFY,
        FAILED_DOWNLOAD
    }

    /**
     * A validated Hello.
     *
     * @param blocklistVersion the signed abuse blocklist the agent holds; empty when it holds none (ADR 0041)
     * @param machine what the laptop is besides its GPUs; null from an agent that doesn't say (ADR 0087)
     */
    record AgentHello(
            String os,
            String agentVersion,
            List<ReportedGpu> gpus,
            String blocklistVersion,
            @Nullable Machine machine) {

        /** A Hello from an agent that says nothing about the laptop besides its GPUs. */
        public AgentHello(String os, String agentVersion, List<ReportedGpu> gpus, String blocklistVersion) {
            this(os, agentVersion, gpus, blocklistVersion, null);
        }

        public AgentHello {
            gpus = List.copyOf(gpus);
        }
    }

    /**
     * A laptop's processor, memory and disk, each null when it couldn't be read: "Not reported", never a guess.
     *
     * @param jobMemoryMb the most of its memory one job gets: from an app older than {@code linuxMemoryMb}, its owner's
     *     share alone
     * @param takesSecrets whether its app gives a job the renter's secrets (ADR 0088)
     * @param linuxMemoryMb the memory its jobs' Linux side has
     * @param diskLimitGb the most disk its owner lets that side use
     * @param takesPieces whether its app copies files while they're uploaded (ADR 0104)
     */
    record Machine(
            @Nullable String cpuName,
            @Nullable Integer cpuCores,
            @Nullable Integer memoryMb,
            @Nullable Integer diskMb,
            @Nullable Integer jobMemoryMb,
            boolean takesSecrets,
            @Nullable Integer linuxMemoryMb,
            @Nullable Integer diskLimitGb,
            boolean takesPieces) {}

    /** One GPU as the agent reports it. */
    record ReportedGpu(
            String uuid,
            String model,
            int vramMb,
            @Nullable String driverVersion,
            @Nullable String cudaDriverVersion,
            @Nullable String computeCapability) {}
}
