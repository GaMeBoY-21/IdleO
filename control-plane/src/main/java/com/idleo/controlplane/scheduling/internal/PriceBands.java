package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.sessions.GpuClasses;
import java.util.List;

/**
 * The price range suggested to a host (ADR 0023): the listed prices of the other active hosts with its GPU model,
 * without the top and bottom 10%, and from 5 hosts never fewer than the single highest and lowest, so one odd price
 * can't set an edge. With fewer than {@link #MIN_SAMPLE} such hosts, the default for its GPU memory class.
 */
final class PriceBands {

    static final int MIN_SAMPLE = 3;

    /** From this many hosts, at least the one highest and one lowest price are left out. */
    static final int TRIM_FROM = 5;

    /** @param sampleSize the hosts the range comes from; 0 when it's the class default */
    record Band(HourlyPrice low, HourlyPrice high, int sampleSize) {}

    private PriceBands() {}

    /** {@code peerPrices} and the range are all in {@code quote}'s currency: the host's owner's (ADR 0066). */
    static Band of(
            List<HourlyPrice> peerPrices, int vramMb, SchedulingProperties properties, ExchangeRates.Quote quote) {
        if (peerPrices.size() < MIN_SAMPLE) {
            var fallback = properties.priceBandDefaults().get(gpuClassGb(vramMb));
            return new Band(
                    asked(HourlyPrice.ofPaisePerMinute(fallback.lowPaisePerMin()), quote),
                    asked(HourlyPrice.ofPaisePerMinute(fallback.highPaisePerMin()), quote),
                    0);
        }
        var prices = peerPrices.stream().sorted().toList();
        int trim = prices.size() >= TRIM_FROM ? Math.max(1, prices.size() / 10) : 0;
        var kept = prices.subList(trim, prices.size() - trim);
        return new Band(kept.getFirst(), kept.getLast(), kept.size());
    }

    /** A price in the owner's currency, at the reference rate: what a host asks has no margin of ours in it. */
    static HourlyPrice asked(HourlyPrice price, ExchangeRates.Quote quote) {
        return new HourlyPrice(quote.convert(price.perHour(), quote.currency()));
    }

    /** The largest class at or below the GPU's memory; the smallest class below it. */
    static int gpuClassGb(int vramMb) {
        return GpuClasses.GB.reversed().stream()
                .filter(gb -> vramMb >= GpuClasses.mb(gb))
                .findFirst()
                .orElse(GpuClasses.GB.getFirst());
    }
}
