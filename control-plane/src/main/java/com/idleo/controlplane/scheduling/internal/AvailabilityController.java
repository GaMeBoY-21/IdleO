package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.sessions.RenterTerms;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What's available now (ADR 0019): one row per GPU model and memory size among hosts that are
 * active, listed and online, with how many are free and their prices. Renters choose a template and a maximum price,
 * never a host, so no host is named. Counts of hosts are for signed-in people only: what anyone may see, cached, is
 * {@link PublicAvailabilityController}'s (ADR 0029).
 */
@RestController
@RequestMapping("/v1/availability")
class AvailabilityController {

    private final CandidateFinder candidates;
    private final AccountProfiles profiles;
    private final ExchangeRates rates;

    AvailabilityController(CandidateFinder candidates, AccountProfiles profiles, ExchangeRates rates) {
        this.profiles = profiles;
        this.rates = rates;
        this.candidates = candidates;
    }

    /** Prices in minor units of the renter's currency a minute, rounded up; the median is the lower of the two middle prices when there's an even number. */
    record PriceStats(int min, int median, int max) {}

    /** The same an hour, exactly. */
    record HourlyPriceStats(long min, long median, long max) {}

    /**
     * One kind of GPU.
     *
     * @param hostsOnline active, listed hosts with this GPU whose agent is online
     * @param hostsIdle those that could take a session now
     * @param pricePaisePerMin among the online ones, and {@code pricePerHour} the same an hour, as this renter would pay
     */
    record GpuAvailability(
            String gpuModel,
            int vramMb,
            int hostsOnline,
            int hostsIdle,
            PriceStats pricePaisePerMin,
            HourlyPriceStats pricePerHour) {}

    /** @param currency what the prices are in: the renter's (ADR 0066) */
    record Availability(List<GpuAvailability> gpus, String currency) {}

    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping
    Availability get(@AuthenticationPrincipal CurrentUser user) {
        var terms = RenterTerms.browsing(profiles.of(user.id()), rates);
        record Kind(String model, int vramMb) {}
        var byKind = new TreeMap<Kind, List<CandidateFinder.Looked>>(
                Comparator.comparing(Kind::model).thenComparingInt(Kind::vramMb));
        // Free means free for the smallest session: online, current, owner away, cool, idle, its disk known.
        for (var looked : candidates.look()) {
            if (looked.online()
                    && terms.allow(
                            looked.candidate().price(), looked.candidate().country())) {
                byKind.computeIfAbsent(
                                new Kind(
                                        looked.candidate().gpuModel(),
                                        looked.candidate().gpuVramMb()),
                                kind -> new ArrayList<>())
                        .add(looked);
            }
        }
        var rows = new ArrayList<GpuAvailability>();
        for (Map.Entry<Kind, List<CandidateFinder.Looked>> entry : byKind.entrySet()) {
            var prices = entry.getValue().stream()
                    .map(looked -> terms.priceOf(looked.candidate().price()))
                    .sorted()
                    .toList();
            var median = prices.get((prices.size() - 1) / 2);
            rows.add(new GpuAvailability(
                    entry.getKey().model(),
                    entry.getKey().vramMb(),
                    prices.size(),
                    (int) entry.getValue().stream()
                            .filter(CandidateFinder.Looked::free)
                            .count(),
                    new PriceStats(
                            prices.getFirst().perMinuteRoundedUp(),
                            median.perMinuteRoundedUp(),
                            prices.getLast().perMinuteRoundedUp()),
                    new HourlyPriceStats(
                            prices.getFirst().perHour().minorUnits(),
                            median.perHour().minorUnits(),
                            prices.getLast().perHour().minorUnits())));
        }
        return new Availability(rows, terms.quote().currency().getCurrencyCode());
    }
}
