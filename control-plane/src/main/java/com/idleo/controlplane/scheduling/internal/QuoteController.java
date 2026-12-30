package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.sessions.CreateSessionRequest;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.PickedGpus;
import com.idleo.controlplane.sessions.PriceCeilings;
import com.idleo.controlplane.sessions.SessionRequests;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A quote for a booking before it's made (ADR 0019): the same body as {@code POST /v1/sessions}, run through the same
 * check ({@link SessionRequests}), so a request that quotes cleanly books cleanly. It reserves nothing. The hold is
 * the one booking makes ({@link CreditReservations#holdFor}), and the hosts that fit are found by the scheduler's own
 * filters, so the quote and the booking that follows never disagree. Two differences from booking (ADR 0021): the
 * input may be left out, so the price shows while an upload is still going; and a quote without a maximum price
 * uses the server's ceiling, as booking would, or is refused with no-gpu-free when no GPU fits. A quote for the GPU the renter
 * picked (ADR 0087) is at its price, and is refused as booking it would be: gone, too small for the job, or theirs.
 */
@RestController
@RequestMapping("/v1/session-quotes")
class QuoteController {

    private final SessionRequests requests;
    private final CreditReservations reservations;
    private final CandidateFinder candidates;
    private final PriceCeilings ceilings;
    private final PickedGpus pickedGpus;
    private final AccountProfiles profiles;
    private final ExchangeRates rates;
    private final Markets markets;

    QuoteController(
            SessionRequests requests,
            CreditReservations reservations,
            CandidateFinder candidates,
            PriceCeilings ceilings,
            PickedGpus pickedGpus,
            AccountProfiles profiles,
            ExchangeRates rates,
            Markets markets) {
        this.markets = markets;
        this.profiles = profiles;
        this.rates = rates;
        this.requests = requests;
        this.reservations = reservations;
        this.candidates = candidates;
        this.ceilings = ceilings;
        this.pickedGpus = pickedGpus;
    }

    /** The lowest and highest price, in minor units of the renter's currency a minute, rounded up. */
    record PriceRange(int min, int max) {}

    /** The lowest and highest price, in minor units of their currency an hour. */
    record HourlyRange(long min, long max) {}

    /**
     * The rates the quote used, when a host that fits is paid in another currency than the renter pays in (ADR 0066). Booking
     * with {@code fxQuoteId} gets these rates or is refused.
     *
     * @param marginPercent our margin, in the prices already
     * @param hostPrices what those hosts ask, each in its own currency
     */
    record QuoteConversion(
            UUID fxQuoteId,
            LocalDate ratesOf,
            String ratesFrom,
            BigDecimal marginPercent,
            List<HostPriceRange> hostPrices) {}

    /** The lowest and highest price an hour among the hosts paid in one currency. */
    record HostPriceRange(String currency, long min, long max) {}

    /**
     * What booking this request would mean.
     *
     * @param holdPaise what booking holds: 30 minutes at the maximum price, up to the maximum spend
     * @param availablePaise the renter's credit not already held
     * @param enoughCredit the hold fits in the available credit; booking is refused with insufficient-credit if not
     * @param hostsFitNow hosts that could take it right now
     * @param pricePaisePerMin the prices of those hosts; null when none fits
     * @param ceilingPaisePerMin the maximum price the booking would have: the renter's, or, when left out, the
     *     highest price among the GPUs that fit now
     * @param currency what every amount and price here is in: minor units of the renter's currency, whatever the field is
     *     called
     * @param pricePerHour {@code pricePaisePerMin} an hour, exactly, and {@code ceilingPerHour} the ceiling
     * @param conversion the rates used, when a host that fits is paid in another currency
     * @param gpuModels the names of the graphics cards of those hosts, each once: any of them may run the job, and a
     *     renter sees which before booking (ADR 0085)
     * @param jobMemoryMb the memory the job would get on those hosts, the least and the most of them (each gives what it
     *     lends, up to the template's most); null when none fits
     * @param vramNeededMb the GPU memory the booking would ask for: the renter's, or what the template and the size of
     *     the renter's uploaded model need (ADR 0022)
     * @param arriving while an uploaded input is still arriving, when the booking can be made (ADR 0104); null once all
     *     are complete
     */
    record QuoteResponse(
            long holdPaise,
            long availablePaise,
            boolean enoughCredit,
            int hostsFitNow,
            @Nullable PriceRange pricePaisePerMin,
            int ceilingPaisePerMin,
            int vramNeededMb,
            String currency,
            @Nullable HourlyRange pricePerHour,
            long ceilingPerHour,
            @Nullable QuoteConversion conversion,
            List<String> gpuModels,
            @Nullable MemoryRange jobMemoryMb,
            SessionRequests.@Nullable Arriving arriving) {}

    /** The least and the most memory a job would get, in MB. */
    record MemoryRange(int min, int max) {}

    @NeedsKeyScope(KeyScope.SESSION_WRITE)
    @PostMapping
    QuoteResponse create(@AuthenticationPrincipal CurrentUser user, @Valid @RequestBody CreateSessionRequest request) {
        var checked = requests.check(user.id(), request, true);
        var needs = GpuNeeds.of(checked);
        var renter = profiles.of(user.id());
        markets.requireRenting(renter.country());
        var terms = request.terms(renter, rates);
        var maxPrice = request.maxPrice(renter);
        var picked = request.gpu() == null
                ? null
                : pickedGpus.check(user.id(), request.gpu(), request.shownPrice(renter), needs, terms);
        var ceiling = picked == null ? ceilings.ceiling(user.id(), maxPrice, needs, terms) : picked.price();
        var hold = reservations.holdFor(ceiling, renter.money(request.maxSpendPaise()));
        var available = reservations.available(user.id());
        var fit = candidates.free(user.id(), ceiling, needs, terms).stream()
                .filter(candidate -> picked == null || candidate.hostId().equals(picked.hostId()))
                .toList();
        var prices = fit.stream()
                .map(candidate -> terms.priceOf(candidate.price()))
                .sorted()
                .toList();
        return new QuoteResponse(
                hold.minorUnits(),
                available.minorUnits(),
                !hold.isGreaterThan(available),
                fit.size(),
                prices.isEmpty()
                        ? null
                        : new PriceRange(
                                prices.getFirst().perMinuteRoundedUp(),
                                prices.getLast().perMinuteRoundedUp()),
                ceiling.perMinuteRoundedUp(),
                checked.vramNeededMb(),
                renter.currencyCode(),
                prices.isEmpty()
                        ? null
                        : new HourlyRange(
                                prices.getFirst().perHour().minorUnits(),
                                prices.getLast().perHour().minorUnits()),
                ceiling.perHour().minorUnits(),
                conversion(
                        terms.quote(),
                        fit.stream().map(SchedulableHosts.Candidate::price).toList()),
                fit.stream()
                        .map(SchedulableHosts.Candidate::gpuModel)
                        .distinct()
                        .sorted()
                        .toList(),
                memory(fit, checked.template().memoryMb()),
                checked.arriving());
    }

    /** What the job would get on each of these, when there are any. */
    private static @Nullable MemoryRange memory(List<SchedulableHosts.Candidate> fit, int mostMb) {
        var given = fit.stream()
                .mapToInt(host -> {
                    var lends = GpuNeeds.lends(host.facts());
                    return lends == null ? mostMb : Math.min(lends, mostMb);
                })
                .summaryStatistics();
        return fit.isEmpty() ? null : new MemoryRange(given.getMin(), given.getMax());
    }

    private static @Nullable QuoteConversion conversion(ExchangeRates.Quote quote, List<HourlyPrice> hosts) {
        var byCurrency = new TreeMap<String, List<HourlyPrice>>();
        hosts.forEach(price -> byCurrency
                .computeIfAbsent(price.perHour().currencyCode(), code -> new ArrayList<>())
                .add(price));
        byCurrency.remove(quote.currency().getCurrencyCode());
        if (byCurrency.isEmpty() || quote.id() == null) {
            return null;
        }
        return new QuoteConversion(
                quote.id(),
                Objects.requireNonNull(quote.asOf()),
                Objects.requireNonNull(quote.source()),
                BigDecimal.valueOf(quote.marginBasisPoints(), 2),
                byCurrency.entrySet().stream()
                        .map(one -> new HostPriceRange(
                                one.getKey(),
                                Collections.min(one.getValue()).perHour().minorUnits(),
                                Collections.max(one.getValue()).perHour().minorUnits()))
                        .toList());
    }
}
