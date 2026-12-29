package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.MoneyText;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.messaging.Blocks;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.PickedGpus;
import com.idleo.controlplane.sessions.RenterTerms;
import com.idleo.controlplane.sessions.SessionBookings;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

/**
 * Renting the laptop a renter picked (ADR 0087). It's read afresh, under a lock on its row, so what they're told is what it is:
 * theirs at the price they saw, or why not, with up to {@link #SIMILAR} others free now to look at. Never another in its place.
 */
@Component
class PickedLaptops implements PickedGpus {

    static final int SIMILAR = 3;

    private final SchedulableHosts hosts;
    private final HostOwners owners;
    private final Blocks blocks;
    private final Fleet fleet;
    private final GpuList list;
    private final SessionBookings sessions;
    private final SessionMatcher matcher;

    PickedLaptops(
            SchedulableHosts hosts,
            HostOwners owners,
            Blocks blocks,
            Fleet fleet,
            GpuList list,
            SessionBookings sessions,
            SessionMatcher matcher) {
        this.hosts = hosts;
        this.owners = owners;
        this.blocks = blocks;
        this.fleet = fleet;
        this.list = list;
        this.sessions = sessions;
        this.matcher = matcher;
    }

    @Override
    public void hold(UUID gpu) {
        hosts.byListing(gpu).ifPresent(hosts::lockForPick);
    }

    @Override
    public Picked check(UUID renterId, UUID gpu, @Nullable HourlyPrice shown, GpuNeeds needs, RenterTerms terms) {
        var hostId = hosts.byListing(gpu).orElseThrow(PickedLaptops::unknown);
        if (owners.owns(renterId, hostId)) {
            throw ApiProblem.of(Problem.OWN_GPU, "This is your own laptop: you can't rent it.");
        }
        var view = fleet.read(List.of(hostId));
        var host = view.hosts().stream().findFirst().orElse(null);
        if (host == null) {
            throw gone("offline", "It isn't offered any more.", List.of());
        }
        var laptop = host.candidate();
        if (!laptop.openTo(renterId)) {
            throw unknown();
        }
        if (host.agent() == null && !view.presenceKnown()) {
            throw gone("unknown", "We can't tell just now whether it's free. Try again in a moment.", List.of());
        }
        // Someone who blocked them, or whom they blocked: it looks offline, and why is nobody's to know.
        if (host.agent() == null || blocks.of(renterId).contains(laptop.ownerId())) {
            throw gone("offline", "It has gone offline.", list.similar(renterId, laptop, needs, terms, SIMILAR));
        }
        if (!terms.allow(laptop.price(), laptop.country())) {
            throw ApiProblem.invalid("hostsIn", "This GPU isn't where you let this session run.");
        }
        var looked = CandidateFinder.look(view, host);
        var missing = needs.missing(laptop, looked.freeDiskMb());
        if (!missing.isEmpty()) {
            throw ApiProblem.of(
                    Problem.GPU_CANNOT_RUN,
                    "This job can't run on that laptop: "
                            + missing.stream().map(GpuNeeds.Missing::words).collect(Collectors.joining(", and "))
                            + ".",
                    Map.of(
                            "missing",
                            missing.stream().map(GpuNeeds.Missing::code).toList(),
                            "similar",
                            list.similar(renterId, laptop, needs, terms, SIMILAR)));
        }
        if (!looked.free()) {
            boolean busy = CandidateFinder.busy(view, host);
            throw gone(
                    busy ? GpuList.IN_USE : GpuList.PAUSED,
                    busy ? "Someone else has just rented it." : "Its owner has paused it.",
                    list.similar(renterId, laptop, needs, terms, SIMILAR));
        }
        var price = terms.priceOf(laptop.price());
        if (shown != null && !shown.equals(price)) {
            throw ApiProblem.of(
                    Problem.GPU_PRICE_CHANGED,
                    "It's " + MoneyText.format(price.perHour()) + " an hour now, not "
                            + MoneyText.format(shown.perHour()) + ".",
                    Map.of(
                            "pricePerHour",
                            price.perHour().minorUnits(),
                            "currency",
                            price.perHour().currencyCode()));
        }
        return new Picked(hostId, laptop.gpuModel(), laptop.gpuVramMb(), price);
    }

    private static ApiProblem unknown() {
        return ApiProblem.of(Problem.NOT_FOUND, "There is no such GPU.");
    }

    private static ApiProblem gone(String state, String why, List<GpuList.Gpu> similar) {
        return ApiProblem.of(
                Problem.GPU_GONE, why + " Nothing was charged.", Map.of("state", state, "similar", similar));
    }

    @Override
    public void offer(UUID sessionId, UUID hostId) {
        var request = sessions.bookingRequest(sessionId).orElseThrow();
        var laptop = fleet.read(List.of(hostId)).hosts().stream().findFirst().map(Fleet.Host::candidate);
        try {
            if (laptop.isPresent()
                    && matcher.offerPicked(
                            request,
                            new Scoring.Candidate(
                                    hostId,
                                    request.maxPrice(),
                                    laptop.get().price(),
                                    laptop.get().gpuUuid(),
                                    GpuNeeds.lends(laptop.get().facts())))) {
                return;
            }
        } catch (DataIntegrityViolationException taken) {
            // The one-live-session index: it's running something after all.
        }
        throw gone(GpuList.IN_USE, "Someone else has just rented it.", List.of());
    }
}
