package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.JobNeeds;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which jobs an owner's laptop can't take, and what would change that, so no owner is left waiting for a job that will never
 * come. The judge is {@link GpuNeeds#missing}, as for matching and the list of GPUs: here only the numbers are added. It
 * lives in scheduling because it reads what jobs need, which hosts may not.
 */
@RestController
class LaptopJobsController {

    /** A disk limit is offered in steps of this many GB, as the app's slider has them. */
    private static final int DISK_STEP_GB = 5;

    /** The largest share of the laptop's memory its app lets its owner lend (`Limits::MEMORY_CHOICES`). */
    private static final int MOST_SHARE_PERCENT = 90;

    private final HostOwners owners;
    private final SchedulableHosts hosts;
    private final Fleet fleet;
    private final JobNeeds jobs;

    LaptopJobsController(HostOwners owners, SchedulableHosts hosts, Fleet fleet, JobNeeds jobs) {
        this.owners = owners;
        this.hosts = hosts;
        this.fleet = fleet;
        this.jobs = jobs;
    }

    /**
     * One job this laptop can't take, for one reason.
     *
     * @param job its name, as renters see it
     * @param reason {@code gpu-memory}, {@code memory}, {@code disk}, {@code driver} or {@code app}
     * @param neededMb what the job needs of that: GPU memory, memory or free disk, in MB; 0 for the others
     * @param raiseDiskLimitToGb for {@code disk}: the disk limit in the app that would make room, when the app said its own
     * @param raiseShareWouldDo for {@code memory}: lending jobs a larger share of the memory would be enough
     */
    @Schema(name = "LaptopJobRuledOut")
    record RuledOut(
            String job,

            @Schema(allowableValues = {"gpu-memory", "memory", "disk", "driver", "app"})
            String reason,

            int neededMb,
            @Nullable Integer raiseDiskLimitToGb,
            boolean raiseShareWouldDo) {}

    /** @param ruledOut empty when it can take every job, and when it isn't listed yet */
    @Schema(name = "LaptopJobs")
    record Jobs(List<RuledOut> ruledOut) {}

    /** Another user's host is a 404. */
    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping("/v1/hosts/{hostId}/jobs")
    Jobs get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID hostId) {
        if (!owners.owns(user.id(), hostId)) {
            throw ApiProblem.of(Problem.NOT_FOUND, "No such host.");
        }
        var listed = hosts.listedForBatch(List.of(hostId)).stream().findFirst();
        if (listed.isEmpty()) {
            return new Jobs(List.of());
        }
        var laptop = listed.get();
        var view = fleet.read(List.of(hostId));
        // Free disk is known only while it's connected: offline, disk rules nothing out.
        Integer freeDisk = view.hosts().stream()
                .filter(host -> host.agent() != null)
                .findFirst()
                .map(host -> CandidateFinder.look(view, host).freeDiskMb())
                .orElse(null);
        return new Jobs(jobs.all().stream()
                .flatMap(job -> job.needs().missing(laptop, freeDisk == null ? Integer.MAX_VALUE : freeDisk).stream()
                        .map(missing -> ruledOut(job, missing, laptop.facts(), freeDisk)))
                .toList());
    }

    private static RuledOut ruledOut(
            JobNeeds.Job job, GpuNeeds.Missing missing, SchedulableHosts.Facts facts, @Nullable Integer freeDisk) {
        int needed = switch (missing) {
            case GPU_MEMORY -> job.needs().vramMb();
            case MEMORY -> job.needs().memoryMb();
            case DISK -> job.needs().diskMb();
            case DRIVER, APP, APP_PIECES -> 0;
        };
        var limit = facts.diskLimitGb();
        Integer raiseTo = null;
        if (missing == GpuNeeds.Missing.DISK && limit != null && freeDisk != null) {
            int shortGb = Math.ceilDiv(needed - Math.max(0, freeDisk), 1024);
            raiseTo = Math.ceilDiv(limit + shortGb, DISK_STEP_GB) * DISK_STEP_GB;
        }
        return new RuledOut(
                job.name(),
                missing.code(),
                needed,
                raiseTo,
                missing == GpuNeeds.Missing.MEMORY && shareWouldDo(job, facts));
    }

    private static boolean shareWouldDo(JobNeeds.Job job, SchedulableHosts.Facts facts) {
        var memory = facts.memoryMb();
        if (memory == null) {
            return false;
        }
        int linux = facts.linuxMemoryMb() == null ? memory / 2 : facts.linuxMemoryMb();
        return Math.min(memory * MOST_SHARE_PERCENT / 100, linux - GpuNeeds.LINUX_KEEPS_MB)
                >= job.needs().memoryMb();
    }
}
