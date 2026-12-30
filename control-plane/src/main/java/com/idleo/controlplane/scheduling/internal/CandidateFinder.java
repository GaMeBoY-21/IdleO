package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.messaging.Blocks;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.RenterTerms;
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
 * the CUDA version it needs ({@link GpuNeeds}, the same rule as the agent's {@code MIN_NVIDIA_DRIVER}, ADR 0042); not the
 * renter's own, nor one of someone blocked (ADR 0087).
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
    private final Blocks blocks;

    CandidateFinder(Fleet fleet, Blocks blocks) {
        this.blocks = blocks;
        this.fleet = fleet;
    }

    /**
     * A listed host as the scheduler sees it now.
     *
     * @param online its agent's presence is live and it isn't paused: a paused host is neither offered sessions nor
     *     counted in availability or its price range
     * @param free it could take a session now: not paused, online, current, owner away, every GPU below its cap, at
     *     least what its owner keeps free on its disk (a host that hasn't reported its free disk has none), no live
     *     session
     * @param cachedImages the job images already on its machine, as digests, from its last heartbeat
     * @param freeDiskMb its free disk beyond what its owner keeps
     */
    record Looked(
            SchedulableHosts.Candidate candidate,
            boolean online,
            boolean free,
            List<String> cachedImages,
            @Nullable Integer freeDiskMb) {}

    /**
     * Candidates for a booking, best first.
     *
     * @param presenceKnown presence was read: when it wasn't, an empty list says nothing about whether a host could
     *     take the session, and the booking isn't ended for it (SessionMatcher)
     */
    record Found(List<Scoring.Scored> ranked, boolean presenceKnown) {}

    /**
     * What a session asks of a host: what its job {@code needs}, at most {@code maxPrice} (null when any price does), by
     * {@code terms}, which turn its price into the renter's currency and keep it where they chose (ADR 0066). {@code renterId}
     * is who it's for: never offered their own laptop, nor one of a person in {@code blocked}, either way round (ADR 0087).
     */
    private record Asked(
            @Nullable HourlyPrice maxPrice, GpuNeeds needs, RenterTerms terms, UUID renterId, Set<UUID> blocked) {

        boolean allows(SchedulableHosts.Candidate candidate) {
            return candidate.openTo(renterId)
                    && !blocked.contains(candidate.ownerId())
                    && terms.allow(candidate.price(), candidate.country())
                    && (maxPrice == null || terms.priceOf(candidate.price()).compareTo(maxPrice) <= 0);
        }
    }

    private Asked asked(SessionBookings.BookingRequest request) {
        return new Asked(
                request.maxPrice(),
                new GpuNeeds(
                        request.vramNeededMb(),
                        request.diskNeededMb(),
                        request.memoryNeededMb(),
                        request.cudaNeeded(),
                        request.secrets(),
                        request.pieces()),
                request.terms(),
                request.renterId(),
                blocks.of(request.renterId()));
    }

    /** Each listed host anyone may rent, with whether it's online and free for the smallest session. */
    List<Looked> look() {
        var view = fleet.recent();
        return view.hosts().stream()
                .filter(host -> host.candidate().openTo(null))
                .map(host -> look(view, host))
                .toList();
    }

    /** A laptop as it is now, free or not for a job that needs little; {@link #fitting} asks about a job's own needs. */
    static Looked look(Fleet.View view, Fleet.Host host) {
        var candidate = host.candidate();
        var agent = host.agent();
        boolean free = agent != null
                && !candidate.paused()
                && !agent.updateRequired()
                && !agent.ownerActive()
                && !agent.outOfDate()
                && !agent.mirroredNetwork()
                && agent.failedChecks().isEmpty()
                && agent.gpuTempsC().stream().allMatch(temp -> temp < candidate.gpuTempCapC())
                && Objects.requireNonNullElse(freeDiskMb(host), -1) >= 0
                && !busy(view, host);
        return new Looked(
                candidate,
                agent != null && !candidate.paused(),
                free,
                agent == null ? List.of() : agent.cachedImages(),
                freeDiskMb(host));
    }

    static boolean busy(Fleet.View view, Fleet.Host host) {
        return host.busy() || view.taken(host.candidate().hostId());
    }

    /** Its free disk beyond what its owner keeps; null when it hasn't said. */
    static @Nullable Integer freeDiskMb(Fleet.Host host) {
        var agent = host.agent();
        return agent == null || agent.freeDiskMb() == null
                ? null
                : Integer.valueOf(agent.freeDiskMb() - host.candidate().keepFreeMb());
    }

    /** Free hosts that have what the job needs and may be offered to this renter, at or under {@code maxPrice}. */
    List<SchedulableHosts.Candidate> free(
            UUID renterId, @Nullable HourlyPrice maxPrice, GpuNeeds needs, RenterTerms terms) {
        var asked = new Asked(maxPrice, needs, terms, renterId, blocks.of(renterId));
        return freeNow(asked, Set.of()).hosts().stream().map(Looked::candidate).toList();
    }

    private record Looks(List<Looked> hosts, boolean presenceKnown) {}

    /** From the shared view; from a fresh one before saying there are none. */
    private Looks freeNow(Asked question, Set<UUID> excluded) {
        long asked = System.nanoTime();
        var view = fleet.recent();
        var looks = fitting(view, question, excluded);
        if (!looks.hosts().isEmpty()) {
            return looks;
        }
        var since = fleet.since(asked, view);
        return since == view ? looks : fitting(since, question, excluded);
    }

    private static Looks fitting(Fleet.View view, Asked asked, Set<UUID> excluded) {
        return new Looks(
                view.hosts().stream()
                        .filter(host -> asked.allows(host.candidate())
                                && !excluded.contains(host.candidate().hostId()))
                        .map(host -> look(view, host))
                        .filter(Looked::free)
                        .filter(looked -> asked.needs()
                                .missing(looked.candidate(), looked.freeDiskMb())
                                .isEmpty())
                        .toList(),
                view.presenceKnown());
    }

    /** Candidates, best first, and whether presence was known. */
    Found find(SessionBookings.BookingRequest request, Collection<UUID> alreadyOffered) {
        return ranked(request, freeNow(asked(request), Set.copyOf(alreadyOffered)));
    }

    /** The same from a view read now: for a booking none of {@link #find}'s could take after all. */
    Found findAgain(SessionBookings.BookingRequest request, Collection<UUID> alreadyOffered) {
        var now = fleet.since(System.nanoTime(), fleet.recent());
        return ranked(request, fitting(now, asked(request), Set.copyOf(alreadyOffered)));
    }

    /**
     * Those of {@code candidates} that still meet the booking, read again now, at their price now, in the order given:
     * a host may have been booked, paused, gone offline or changed its price since the view was read.
     */
    List<Scoring.Candidate> stillFree(SessionBookings.BookingRequest request, List<Scoring.Candidate> candidates) {
        var ids = candidates.stream().map(Scoring.Candidate::hostId).toList();
        var free = fitting(fleet.read(ids), asked(request), Set.of()).hosts().stream()
                .collect(Collectors.toMap(looked -> looked.candidate().hostId(), looked -> offerable(request, looked)));
        return ids.stream().map(free::get).filter(Objects::nonNull).toList();
    }

    /** The host is booked: not free for anyone else looking at the shared view. */
    void matched(UUID hostId) {
        fleet.matched(hostId);
    }

    private static Scoring.Candidate offerable(SessionBookings.BookingRequest request, Looked looked) {
        var candidate = looked.candidate();
        return new Scoring.Candidate(
                candidate.hostId(),
                request.terms().priceOf(candidate.price()),
                candidate.price(),
                candidate.gpuUuid(),
                GpuNeeds.lends(candidate.facts()));
    }

    private static Found ranked(SessionBookings.BookingRequest request, Looks looks) {
        var digest = Scoring.digest(request.spec().getImage());
        return new Found(
                looks.hosts().stream()
                        .map(looked -> new Scoring.Scored(
                                offerable(request, looked),
                                Scoring.score(
                                        request.terms()
                                                .priceOf(looked.candidate().price()),
                                        request.maxPrice(),
                                        looked.candidate().reliability(),
                                        looked.candidate().bandwidth(),
                                        looked.cachedImages().contains(digest))))
                        .sorted(Scoring.BEST_FIRST)
                        .toList(),
                looks.presenceKnown());
    }
}
