package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.hosts.AgentVersions;
import com.idleo.controlplane.hosts.HostHealth;
import com.idleo.controlplane.hosts.HostListings;
import com.idleo.controlplane.hosts.HostPresence;
import com.idleo.controlplane.hosts.HostRatings;
import com.idleo.controlplane.hosts.HostWork;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** A host as its owner sees it, built once for the list, one host and every change to a host. */
@Component
class HostViews {

    record GpuResponse(String model, int vramMb, boolean gone) {}

    /** One thing that lowers a machine's reliability: {@code kind} and, where it's a count, how many. */
    record Lowers(String kind, @Nullable Integer count) {}

    /**
     * How reliable the machine has been, in a word for its owner: {@code label} is good, fair or new (little to go
     * on yet), {@code lowers} what is holding it down. Never says which renter reported, or that an admin marked it.
     */
    record Reliability(String label, List<Lowers> lowers) {}

    /**
     * A host as its owner sees it. {@code online} is whether its agent has a live stream now, and {@code presence}
     * says it in full: ONLINE, OFFLINE, or UNKNOWN when presence couldn't be read (then {@code online} is false, which
     * says nothing: the page says it's checking, never that the laptop is offline); {@code
     * lastSeenAt} is when the agent was last seen, to the minute. {@code paused} is true from the owner's pause until
     * it ends or they resume; {@code pausedUntil} is empty for a pause with no end. {@code agentVersion} is what
     * the agent last reported; {@code updateRequired} says it gets no new job until its app has updated, and {@code
     * updateNotice} why, in plain words (ADR 0094); {@code onlineSince} when its current stream opened, empty while it's offline. {@code currentSession} is what it's
     * running now and what it has earned from that so far, never for whom; empty when it's idle. {@code rating} is
     * its renters' average over the last 90 days, empty until 5 of them have rated it (ADR 0028). {@code
     * updateWaiting} says a newer release of the Windows app is offered to it, which it installs once it's idle (ADR
     * 0034). {@code uploadCapKbps} is the most a job may upload at once on it, in kbit/s: half of the upload its agent
     * measured, never under its floor (ADR 0038); empty until the first speed check. {@code otherLinuxApps} is how many other
     * Linux apps its owner has on it, which share Windows' Linux layer with ours (ADR 0081). {@code newJobsStopped} says it gets
     * no new job, and its unpaid earnings wait, while we look at something it did (ADR 0093). {@code mirroredNetwork} says its
     * WSL is on mirrored networking, so it gets no new job until its owner changes that back; false while it's offline.
     * {@code emergencyStoppedAt} is set from the owner's emergency stop until they turn it off, and {@code
     * maintenanceFrom} and {@code maintenanceUntil} are the maintenance they planned that is still ahead or on (ADR 0107).
     */
    record HostResponse(
            UUID id,
            String name,
            String status,
            boolean online,
            HostPresence.State presence,
            @Nullable Instant lastSeenAt,
            boolean paused,
            @Nullable Instant pausedUntil,
            @Nullable String agentVersion,
            boolean updateRequired,
            @Nullable String updateNotice,
            boolean updateWaiting,
            @Nullable Instant onlineSince,
            HostWork.@Nullable CurrentSession currentSession,
            List<GpuResponse> gpus,
            HostListings.@Nullable Listing listing,
            HostRatings.@Nullable Rating rating,
            @Nullable Integer uploadCapKbps,
            @Nullable Integer otherLinuxApps,
            Reliability reliability,
            boolean newJobsStopped,
            boolean mirroredNetwork,
            java.util.List<String> failedChecks,
            boolean restartPending,
            @Nullable Instant emergencyStoppedAt,
            @Nullable Instant maintenanceFrom,
            @Nullable Instant maintenanceUntil,
            HostHealth.@Nullable HealthMeasurement health,
            Instant createdAt) {}

    private final HostService hosts;
    private final HostListingService listings;
    private final HostPresence presence;
    private final HostWork work;
    private final HostRatings ratings;
    private final AgentReleaseFeed releases;
    private final HostScoreService scores;
    private final AgentVersions versions;
    private final HostLifecycle lifecycle;
    private final HostHealth health;
    private final Clock clock;

    HostViews(
            HostService hosts,
            HostListingService listings,
            HostPresence presence,
            HostWork work,
            HostRatings ratings,
            AgentReleaseFeed releases,
            HostScoreService scores,
            AgentVersions versions,
            HostLifecycle lifecycle,
            HostHealth health,
            Clock clock) {
        this.health = health;
        this.lifecycle = lifecycle;
        this.versions = versions;
        this.scores = scores;
        this.hosts = hosts;
        this.listings = listings;
        this.presence = presence;
        this.work = work;
        this.ratings = ratings;
        this.releases = releases;
        this.clock = clock;
    }

    /** The owner's host, or not-found if it isn't theirs, or host-removed if they removed it. */
    Host owned(UUID owner, UUID hostId) {
        var host = hosts.find(owner, hostId).orElseThrow(HostViews::notFound);
        if (host.removed()) {
            throw ApiProblem.of(Problem.HOST_REMOVED, "This host was removed.");
        }
        return host;
    }

    HostResponse view(Host host) {
        return views(List.of(host)).getFirst();
    }

    /** One presence lookup and one GPU query for the whole list. */
    List<HostResponse> views(Collection<Host> list) {
        var ids = list.stream().map(Host::id).toList();
        var seen = ids.isEmpty() ? new HostPresence.Seen(Map.of(), true) : presence.seen(ids);
        var connections = seen.connections();
        var gpus = hosts.gpus(ids);
        var current = work.current(ids);
        var rated = ids.isEmpty() ? Map.<UUID, HostRatings.Rating>of() : ratings.of(ids);
        var tested = hosts.found(ids);
        var scored = scores.stored(ids);
        var stopped = hosts.stopped(ids);
        var now = Instant.now(clock);
        var planned = lifecycle.planned(ids, now);
        return list.stream()
                .map(host -> {
                    boolean paused = host.paused(now);
                    var connection = connections.get(host.id());
                    var notice = host.removed() || host.agentVersion() == null
                            ? null
                            : versions.of(host.agentVersion()).notice();
                    return new HostResponse(
                            host.id(),
                            host.name(),
                            host.status(),
                            connection != null,
                            seen.state(host.id()),
                            host.lastSeenAt(),
                            paused,
                            paused ? host.pausedUntil() : null,
                            host.agentVersion(),
                            notice != null,
                            notice,
                            !host.removed()
                                    && releases.eligible(host.id(), host.agentVersion())
                                            .isPresent(),
                            connection == null ? null : connection.since(),
                            current.get(host.id()),
                            gpus.getOrDefault(host.id(), List.of()).stream()
                                    .map(gpu -> new GpuResponse(gpu.model(), gpu.vramMb(), gpu.gone()))
                                    .toList(),
                            listings.listing(host.id()).orElse(null),
                            rated.get(host.id()),
                            tested.getOrDefault(host.id(), HostService.Found.NOTHING)
                                    .uploadCapKbps(),
                            tested.getOrDefault(host.id(), HostService.Found.NOTHING)
                                    .otherLinuxApps(),
                            reliability(scored.get(host.id())),
                            stopped.contains(host.id()),
                            connection != null && connection.mirroredNetwork(),
                            connection == null ? List.of() : connection.failedChecks(),
                            connection != null && connection.restartPending(),
                            planned.getOrDefault(host.id(), HostLifecycle.Planned.NOTHING)
                                    .emergencyStoppedAt(),
                            planned.getOrDefault(host.id(), HostLifecycle.Planned.NOTHING)
                                    .maintenanceFrom(),
                            planned.getOrDefault(host.id(), HostLifecycle.Planned.NOTHING)
                                    .maintenanceUntil(),
                            health.latest(host.id()).orElse(null),
                            host.createdAt());
                })
                .toList();
    }

    /** A machine with no score yet is new, with nothing holding it down. */
    static Reliability reliability(HostScoreService.@Nullable Stored stored) {
        if (stored == null) {
            return new Reliability("new", List.of());
        }
        var b = stored.breakdown();
        var lowers = new java.util.ArrayList<Lowers>();
        if (b.sessionsLost() > 0) {
            lowers.add(new Lowers("sessions_lost", b.sessionsLost()));
        }
        if (b.selfTestsFailed() > 0) {
            lowers.add(new Lowers("self_tests_failed", b.selfTestsFailed()));
        }
        if (b.reportsUpheld() + b.flags() > 0) {
            lowers.add(new Lowers("reports", null));
        }
        return new Reliability(b.label().name().toLowerCase(java.util.Locale.ROOT), List.copyOf(lowers));
    }

    static ApiProblem notFound() {
        return ApiProblem.of(Problem.NOT_FOUND, "No such host.");
    }
}
