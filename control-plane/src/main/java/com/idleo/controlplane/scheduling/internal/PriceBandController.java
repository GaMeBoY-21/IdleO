package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.hosts.HostGpus;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The price a host is suggested to ask (ADR 0023). It lives here because it reads every listed host's price, and
 * hosts may not depend on scheduling (ADR 0019). It's in the owner's currency, with every other host's price converted to it
 * (ADR 0066).
 */
@RestController
class PriceBandController {

    private final HostOwners owners;
    private final HostGpus gpus;
    private final SchedulableHosts hosts;
    private final SchedulingProperties properties;
    private final CreditReservations reservations;
    private final AccountProfiles profiles;
    private final ExchangeRates rates;

    PriceBandController(
            HostOwners owners,
            HostGpus gpus,
            SchedulableHosts hosts,
            SchedulingProperties properties,
            CreditReservations reservations,
            AccountProfiles profiles,
            ExchangeRates rates) {
        this.profiles = profiles;
        this.rates = rates;
        this.reservations = reservations;
        this.owners = owners;
        this.gpus = gpus;
        this.hosts = hosts;
        this.properties = properties;
    }

    /**
     * @param lowPerHour the low end, in minor units of {@code currency} an hour, and {@code highPerHour} the high end
     * @param lowPaisePerMin the same a minute, rounded up, as the first API has it, and {@code highPaisePerMin} the high end
     * @param sampleSize how many other hosts with the same GPU model it comes from; 0 when too few have listed one and
     *     it's the default for the GPU's memory class
     * @param gstPercent the GST added to what renters pay (ADR 0039): a listing price is always before it, and a host's
     *     earnings never change with it; zero while no GST is charged
     */
    record PriceBand(
            int lowPaisePerMin,
            int highPaisePerMin,
            int sampleSize,
            int gstPercent,
            long lowPerHour,
            long highPerHour,
            String currency) {}

    /**
     * The band for a GPU that isn't a host yet: the laptop a link is asking to add (ADR 0032). The approval page asks
     * with the model and memory the machine reported, to prefill its price; the range is the same as a host's own
     * would be, from every listed host with that model (the machine isn't one, so none is left out).
     */
    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping("/v1/price-band")
    PriceBand forGpu(
            @AuthenticationPrincipal CurrentUser user, @RequestParam String gpuModel, @RequestParam int vramMb) {
        if (gpuModel.isBlank() || gpuModel.length() > 100 || vramMb < 1 || vramMb > 1_000_000) {
            throw ApiProblem.of(
                    Problem.VALIDATION_FAILED, "gpuModel is 1 to 100 characters and vramMb 1 to 1,000,000.");
        }
        var peers = hosts.listedForBatch().stream()
                .filter(candidate ->
                        candidate.openTo(null) && candidate.gpuModel().equals(gpuModel))
                .toList();
        return band(user.id(), peers, vramMb);
    }

    /** Another user's host is a 404. */
    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping("/v1/hosts/{hostId}/price-band")
    PriceBand get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID hostId) {
        if (!owners.owns(user.id(), hostId)) {
            throw ApiProblem.of(Problem.NOT_FOUND, "No such host.");
        }
        var gpu = gpus.largest(hostId)
                .orElseThrow(() -> ApiProblem.of(
                        Problem.HOST_NO_GPU, "This host's agent hasn't reported a GPU yet; connect it first."));
        var peers = hosts.listedForBatch().stream()
                .filter(candidate -> candidate.openTo(null)
                        && !candidate.hostId().equals(hostId)
                        && candidate.gpuModel().equals(gpu.model()))
                .toList();
        return band(user.id(), peers, gpu.vramMb());
    }

    private PriceBand band(UUID ownerId, List<SchedulableHosts.Candidate> peers, int vramMb) {
        var quote = rates.current(profiles.of(ownerId).currency());
        var band = PriceBands.of(
                peers.stream()
                        .map(SchedulableHosts.Candidate::price)
                        .filter(price -> quote.covers(price.currency()))
                        .map(price -> PriceBands.asked(price, quote))
                        .toList(),
                vramMb,
                properties,
                quote);
        return new PriceBand(
                band.low().perMinuteRoundedUp(),
                band.high().perMinuteRoundedUp(),
                band.sampleSize(),
                // GST is India's: a price in another currency has none added (ADR 0066).
                quote.currency().equals(Paise.INR) ? reservations.gstPercent() : 0,
                band.low().perHour().minorUnits(),
                band.high().perHour().minorUnits(),
                quote.currency().getCurrencyCode());
    }
}
