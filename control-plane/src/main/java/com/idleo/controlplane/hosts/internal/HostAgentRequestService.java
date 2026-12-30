package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.hosts.HostAgentRequests;
import com.idleo.controlplane.hosts.HostHealth;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * A host's agent acting for its owner (see {@link HostAgentRequests}): every request goes through {@link
 * HostLifecycle}, the same code the web app's Hosting tab calls, as the host's owner, so a tray pause and a web pause
 * are one pause.
 */
@Service
class HostAgentRequestService implements HostAgentRequests {

    private final HostLifecycle lifecycle;
    private final HostRepository hosts;
    private final Clock clock;
    private final HostHealth health;

    HostAgentRequestService(HostLifecycle lifecycle, HostRepository hosts, Clock clock, HostHealth health) {
        this.health = health;
        this.lifecycle = lifecycle;
        this.hosts = hosts;
        this.clock = clock;
    }

    @Override
    public void pause(UUID hostId, @Nullable Instant until) {
        lifecycle.pause(owner(hostId), hostId, until);
    }

    @Override
    public void resume(UUID hostId) {
        lifecycle.resume(owner(hostId), hostId);
    }

    @Override
    public void emergencyStop(UUID hostId, boolean stopped) {
        if (stopped) {
            lifecycle.emergencyStop(owner(hostId), hostId);
        } else {
            lifecycle.endEmergencyStop(owner(hostId), hostId);
        }
    }

    @Override
    public void leave(UUID hostId) {
        try {
            lifecycle.remove(owner(hostId), hostId);
        } catch (ApiProblem problem) {
            if (problem.problem() != Problem.HOST_REMOVED) {
                throw problem;
            }
        }
    }

    @Override
    public Optional<Standing> standing(UUID hostId) {
        var now = Instant.now(clock);
        return hosts.findById(hostId).map(host -> {
            var status = HostStatus.valueOf(host.status().toUpperCase(java.util.Locale.ROOT));
            var state = switch (status) {
                case REMOVED -> "removed";
                case SUSPENDED -> "suspended";
                case PENDING, VERIFIED -> "pending";
                case ACTIVE -> host.paused(now) ? "paused" : "active";
            };
            var planned = lifecycle.planned(List.of(hostId), now).getOrDefault(hostId, HostLifecycle.Planned.NOTHING);
            return new Standing(
                    state,
                    "paused".equals(state) ? host.pausedUntil() : null,
                    planned.emergencyStoppedAt() != null,
                    planned.maintenanceFrom(),
                    planned.maintenanceUntil(),
                    health.latest(hostId)
                            .map(HostHealth.HealthMeasurement::note)
                            .orElse(null));
        });
    }

    private UUID owner(UUID hostId) {
        return hosts.findById(hostId)
                .map(Host::ownerUserId)
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "No such host."));
    }
}
