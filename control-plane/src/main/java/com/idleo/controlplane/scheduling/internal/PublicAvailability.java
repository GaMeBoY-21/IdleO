package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.sessions.GpuClasses;
import com.idleo.controlplane.sessions.SessionTotals;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * What a visitor who hasn't signed in may know about the GPUs on offer: for each memory class, whether any host is
 * online and, once at least {@link #MIN_HOSTS} are, the lowest and highest price an hour. Below that, one host's
 * price would be that host's, so only the class's typical range (the one the hosts' price suggestion starts from,
 * {@code scheduling.price-band-defaults}) is given, and it is labelled as typical. It never counts hosts and never
 * names one. A model's measured speed is given the same way: the middle one of at least as many laptops of it. It also says how many sessions have ever run. The answer is worked out at most once a minute, whoever asks.
 */
@Component
@EnableConfigurationProperties(PublicSiteProperties.class)
class PublicAvailability {

    /** Fewest online hosts in a class before its live prices are shown. */
    static final int MIN_HOSTS = 3;

    static final Duration TTL = Duration.ofSeconds(60);
    static final Duration COUNT_TTL = Duration.ofMinutes(10);

    /** Money an hour, in minor units of the answer's currency. */
    record HourlyPriceRange(long min, long max) {}

    /**
     * One memory class.
     *
     * @param online some host of this class is online right now
     * @param livePricePaisePerHour the lowest and highest price among the online hosts; only with at least three
     * @param typicalPricePaisePerHour what a host of this class typically asks, from configuration
     */
    record PublicClassAvailability(
            int gpuMemoryGb,
            boolean online,
            @Nullable HourlyPriceRange livePricePaisePerHour,
            HourlyPriceRange typicalPricePaisePerHour) {}

    /**
     * How fast a model is on the laptops here.
     *
     * @param speed the middle of what the app's own test measured on them, higher is faster
     */
    record MeasuredModel(String model, int gpuMemoryGb, int speed) {}

    /**
     * @param asOf when this was worked out
     * @param currency what every price and amount here is in: what the visitor asked for, at today's reference rate and our
     *     margin, or INR when we have no rate for it (ADR 0066)
     * @param startingCreditPaise a new account's credit, if one has been decided
     * @param sessionsRun how many sessions have ever started on IdleO, counted at most once every ten minutes
     * @param measured the models at least three laptops here were measured with, fastest first; empty until there are any
     */
    record PublicAvailabilityAnswer(
            Instant asOf,
            List<PublicClassAvailability> classes,
            @Nullable Long startingCreditPaise,
            long sessionsRun,
            String currency,
            List<MeasuredModel> measured) {}

    private record Cached(Instant at, PublicAvailabilityAnswer answer) {}

    private record Counted(Instant at, long sessions) {}

    private final CandidateFinder candidates;
    private final SchedulingProperties scheduling;
    private final PublicSiteProperties site;
    private final SessionTotals totals;
    private final Clock clock;
    private final ExchangeRates rates;
    /** By currency: only ones we have a rate for, so a visitor can't grow it. */
    private final Map<String, Cached> cached = new ConcurrentHashMap<>();

    private final AtomicReference<@Nullable Counted> counted = new AtomicReference<>();

    PublicAvailability(
            CandidateFinder candidates,
            SchedulingProperties scheduling,
            PublicSiteProperties site,
            SessionTotals totals,
            Clock clock,
            ExchangeRates rates) {
        this.rates = rates;
        this.totals = totals;
        this.candidates = candidates;
        this.scheduling = scheduling;
        this.site = site;
        this.clock = clock;
    }

    /** In {@code asked}'s currency, if we have a rate for it. */
    PublicAvailabilityAnswer get(Currency asked) {
        var now = Instant.now(clock);
        var held = cached.get(asked.getCurrencyCode());
        if (held != null && Duration.between(held.at(), now).compareTo(TTL) < 0) {
            return held.answer();
        }
        var quote = rates.current(asked);
        if (!quote.covers(Paise.INR)) {
            return get(Paise.INR);
        }
        var fresh = new Cached(now, compute(now, quote));
        cached.put(asked.getCurrencyCode(), fresh);
        return fresh.answer();
    }

    private PublicAvailabilityAnswer compute(Instant now, ExchangeRates.Quote quote) {
        var pricesByClass = new TreeMap<Integer, List<HourlyPrice>>();
        var laptops = candidates.look();
        for (var looked : laptops) {
            if (!looked.online() || !quote.covers(looked.candidate().price().currency())) {
                continue;
            }
            var gb = classOf(looked.candidate().gpuVramMb());
            if (gb != null) {
                pricesByClass
                        .computeIfAbsent(gb, ignored -> new ArrayList<>())
                        .add(quote.forRenter(looked.candidate().price()));
            }
        }
        return new PublicAvailabilityAnswer(
                now,
                rows(pricesByClass, scheduling, quote),
                site.startingCreditPaise() == null
                        ? null
                        : quote.convert(Paise.of(site.startingCreditPaise()), quote.currency())
                                .minorUnits(),
                sessionsRun(now),
                quote.currency().getCurrencyCode(),
                measured(laptops));
    }

    private static List<MeasuredModel> measured(List<CandidateFinder.Looked> laptops) {
        record Kind(String model, Integer gb) {}
        var speeds = new HashMap<Kind, List<Integer>>();
        for (var looked : laptops) {
            var laptop = looked.candidate();
            var gflops = laptop.facts().gflops();
            var gb = classOf(laptop.gpuVramMb());
            if (gflops != null && gb != null) {
                speeds.computeIfAbsent(new Kind(laptop.gpuModel(), gb), ignored -> new ArrayList<>())
                        .add(gflops);
            }
        }
        return speeds.entrySet().stream()
                .filter(kind -> kind.getValue().size() >= MIN_HOSTS)
                .map(kind -> {
                    var sorted = kind.getValue().stream().sorted().toList();
                    return new MeasuredModel(
                            kind.getKey().model(),
                            kind.getKey().gb(),
                            GpuList.speedOf(sorted.get((sorted.size() - 1) / 2)));
                })
                .sorted(Comparator.comparingInt(MeasuredModel::speed).reversed().thenComparing(MeasuredModel::model))
                .toList();
    }

    private long sessionsRun(Instant now) {
        var held = counted.get();
        if (held == null || Duration.between(held.at(), now).compareTo(COUNT_TTL) >= 0) {
            held = new Counted(now, totals.everRun());
            counted.set(held);
        }
        return held.sessions();
    }

    /** The row for every class, whether or not any host is online: the page lists them all. */
    static List<PublicClassAvailability> rows(
            Map<Integer, List<HourlyPrice>> onlinePricesByClass,
            SchedulingProperties scheduling,
            ExchangeRates.Quote quote) {
        var rows = new ArrayList<PublicClassAvailability>();
        for (int gb : GpuClasses.GB) {
            var prices = onlinePricesByClass.getOrDefault(gb, List.of());
            var typical = scheduling.priceBandDefaults().get(gb);
            rows.add(new PublicClassAvailability(
                    gb,
                    !prices.isEmpty(),
                    prices.size() < MIN_HOSTS ? null : liveRange(prices),
                    new HourlyPriceRange(
                            perHour(quote.forRenter(HourlyPrice.ofPaisePerMinute(typical.lowPaisePerMin()))),
                            perHour(quote.forRenter(HourlyPrice.ofPaisePerMinute(typical.highPaisePerMin()))))));
        }
        return rows;
    }

    private static HourlyPriceRange liveRange(List<HourlyPrice> prices) {
        return new HourlyPriceRange(perHour(Collections.min(prices)), perHour(Collections.max(prices)));
    }

    private static long perHour(HourlyPrice price) {
        return price.perHour().minorUnits();
    }

    /** The largest class the card's memory covers; null below the smallest, which no session can use. */
    static @Nullable Integer classOf(int vramMb) {
        return GpuClasses.GB.reversed().stream()
                .filter(gb -> vramMb >= GpuClasses.mb(gb))
                .findFirst()
                .orElse(null);
    }
}
