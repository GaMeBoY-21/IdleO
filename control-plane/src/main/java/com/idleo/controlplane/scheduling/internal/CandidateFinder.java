package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.CudaDrivers;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.sessions.SessionBookings;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Hosts that could take a session, each fact from the module that owns it:
 * active, listed, not paused and big enough (hosts); online, current, owner away, every GPU below the cap, and room
 * on its disk for the session's files once the owner's share is kept free (agent gateway presence, ADRs 0022, 0023);
 * no live session (sessions); not already offered this session; and, for the renter's own image, a GPU whose driver runs
 * the CUDA version it needs ({@link CudaDrivers}, the same rule as the agent's {@code MIN_NVIDIA_DRIVER}, ADR 0042).
 *
 * <p>These are the scheduler's hard filters, in one place: matching, quotes and availability all use {@link #look}
 * (ADR 0019), so a quote that says a host fits never disagrees with the booking that follows.
 *
 * <p>They look at the {@link Fleet}, read once for everyone every few seconds (ADR 0065). An answer that no host fits is
 * always from a view read after the question, and a match checks each host again before offering it ({@link #stillFree}).
 */
@Component
class CandidateFinder {

    private final Fleet fleet;

    CandidateFinder(Fleet fleet) {
        this.fleet = fleet;
    }

    /**
     * A listed host as the scheduler sees it now.
     *
     * @param online its agent's presence is live and it isn't paused: a paused host is neither offered sessions nor
     *     counted in availability or its price range
     * @param free it could take a session now: not paused, online, current, owner away, every GPU below its cap, at
     *     least the disk asked for free beyond what its owner keeps (a host that hasn't reported its free disk has
     *     none), no live session
     * @param cachedImages the job images already on its machine, as digests, from its last heartbeat
     */
    record Looked(SchedulableHosts.Candidate candidate, boolean online, boolean free, List<String> cachedImages) {}

    /**
     * Candidates for a booking, best first.
     *
     * @param presenceKnown presence was read: when it wasn't, an empty list says nothing about whether a host could
     *     take the session, and the booking isn't ended for it (SessionMatcher)
     */
    record Found(List<Scoring.Scored> ranked, boolean presenceKnown) {}

    /** What a session needs of a host; {@code cudaNeeded} null when any driver runs it. */
    private record Needs(
            int maxPricePaisePerMin,
            int vramMb,
            int diskMb,
            @Nullable String cudaNeeded) {

        static Needs of(SessionBookings.BookingRequest request) {
            return new Needs(
                    request.maxPricePaisePerMin(),
                    request.vramNeededMb(),
                    request.diskNeededMb(),
                    request.cudaNeeded());
        }

        boolean met(SchedulableHosts.Candidate candidate) {
            return candidate.pricePaisePerMin() <= maxPricePaisePerMin
                    && candidate.gpuVramMb() >= vramMb
                    && (cudaNeeded == null || CudaDrivers.supports(candidate.gpuDriverVersion(), cudaNeeded));
        }
    }

    /** Each listed host, with whether it's online and free for the smallest session. */
    List<Looked> look() {
        var view = fleet.recent();
        return view.hosts().stream().map(host -> look(view, host, 0)).toList();
    }

    private static Looked look(Fleet.View view, Fleet.Host host, int diskNeededMb) {
        var candidate = host.candidate();
        var agent = host.agent();
        boolean free = agent != null
                && !candidate.paused()
                && !agent.updateRequired()
                && !agent.ownerActive()
                && agent.gpuTempsC().stream().allMatch(temp -> temp < candidate.gpuTempCapC())
                && agent.freeDiskMb() != null
                && agent.freeDiskMb() - candidate.keepFreeMb() >= diskNeededMb
                && !host.busy()
                && !view.taken(candidate.hostId());
        return new Looked(
                candidate,
                agent != null && !candidate.paused(),
                free,
                agent == null ? List.of() : agent.cachedImages());
    }

    /**
     * Free hosts at or under {@code maxPricePaisePerMin} with at least {@code vramNeededMb} and {@code diskNeededMb}, whose
     * GPU's driver runs {@code cudaNeeded} when it's set.
     */
    List<SchedulableHosts.Candidate> free(
            int maxPricePaisePerMin, int vramNeededMb, int diskNeededMb, @Nullable String cudaNeeded) {
        var needs = new Needs(maxPricePaisePerMin, vramNeededMb, diskNeededMb, cudaNeeded);
        return freeNow(needs, Set.of()).hosts().stream().map(Looked::candidate).toList();
    }

    private record Looks(List<Looked> hosts, boolean presenceKnown) {}

    /** From the shared view; from a fresh one before saying there are none. */
    private Looks freeNow(Needs needs, Set<UUID> excluded) {
        long asked = System.nanoTime();
        var view = fleet.recent();
        var looks = fitting(view, needs, excluded);
        if (!looks.hosts().isEmpty()) {
            return looks;
        }
        var since = fleet.since(asked, view);
        return since == view ? looks : fitting(since, needs, excluded);
    }

    private static Looks fitting(Fleet.View view, Needs needs, Set<UUID> excluded) {
        return new Looks(
                view.hosts().stream()
                        .filter(host -> needs.met(host.candidate())
                                && !excluded.contains(host.candidate().hostId()))
                        .map(host -> look(view, host, needs.diskMb()))
                        .filter(Looked::free)
                        .toList(),
                view.presenceKnown());
    }

    /** Candidates, best first, and whether presence was known. */
    Found find(SessionBookings.BookingRequest request, Collection<UUID> alreadyOffered) {
        return ranked(request, freeNow(Needs.of(request), Set.copyOf(alreadyOffered)));
    }

    /** The same from a view read now: for a booking none of {@link #find}'s could take after all. */
    Found findAgain(SessionBookings.BookingRequest request, Collection<UUID> alreadyOffered) {
        var now = fleet.since(System.nanoTime(), fleet.recent());
        return ranked(request, fitting(now, Needs.of(request), Set.copyOf(alreadyOffered)));
    }

    /**
     * Those of {@code candidates} that still meet the booking, read again now, at their price now, in the order given:
     * a host may have been booked, paused, gone offline or changed its price since the view was read.
     */
    List<Scoring.Candidate> stillFree(SessionBookings.BookingRequest request, List<Scoring.Candidate> candidates) {
        var ids = candidates.stream().map(Scoring.Candidate::hostId).toList();
        var free = fitting(fleet.read(ids), Needs.of(request), Set.of()).hosts().stream()
                .collect(Collectors.toMap(looked -> looked.candidate().hostId(), CandidateFinder::offerable));
        return ids.stream().map(free::get).filter(Objects::nonNull).toList();
    }

    /** The host is booked: not free for anyone else looking at the shared view. */
    void matched(UUID hostId) {
        fleet.matched(hostId);
    }

    private static Scoring.Candidate offerable(Looked looked) {
        var candidate = looked.candidate();
        return new Scoring.Candidate(candidate.hostId(), candidate.pricePaisePerMin(), candidate.gpuUuid());
    }

    private static Found ranked(SessionBookings.BookingRequest request, Looks looks) {
        var digest = Scoring.digest(request.spec().getImage());
        return new Found(
                looks.hosts().stream()
                        .map(looked -> new Scoring.Scored(
                                offerable(looked),
                                Scoring.score(
                                        looked.candidate().pricePaisePerMin(),
                                        request.maxPricePaisePerMin(),
                                        looked.candidate().reliability(),
                                        looked.candidate().bandwidth(),
                                        looked.cachedImages().contains(digest))))
                        .sorted(Scoring.BEST_FIRST)
                        .toList(),
                looks.presenceKnown());
    }
}
