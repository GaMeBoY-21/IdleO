package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.billing.EarningDetails;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * What running a job cost a laptop's owner in electricity (ADR 0107): the GPU's measured watts for each minute of work,
 * plus a stated allowance for the rest of the laptop, at the price a unit (kWh) the owner set. An estimate, shown to the
 * owner and never part of any money that moves.
 */
@Component
class Electricity {

    /** The rest of the laptop while a job runs: processor, memory, disk, fans, and what the charger loses. */
    static final int REST_OF_LAPTOP_WATTS = 40;

    /** What a GPU is taken to draw in a minute it didn't say, as many laptop GPUs don't. */
    static final int ASSUMED_GPU_WATTS = 80;

    /** Suggested until the owner sets their own: ₹8 a unit, in India. */
    static final long SUGGESTED_INR_PAISE_PER_KWH = 800;

    /** The most a unit may be set to, in minor units: far above any real tariff. */
    static final long MOST_PER_KWH = 100_000;

    private static final long WATT_MINUTES_PER_KWH = 60_000;

    private final JdbcClient jdbc;
    private final Clock clock;

    Electricity(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The price a unit, and whether it is our suggestion rather than the owner's own. */
    record Price(long perKwh, boolean suggested) {}

    /** The owner's price in {@code currency}, or the suggestion; empty where we have none to suggest. */
    Optional<Price> price(UUID userId, String currency) {
        var own = jdbc.sql("""
                        select paise_per_kwh from billing.electricity_prices
                        where user_id = :user and currency = :currency
                        """)
                .param("user", userId)
                .param("currency", currency)
                .query(Long.class)
                .optional()
                .map(perKwh -> new Price(perKwh, false));
        return own.isPresent() || !"INR".equals(currency)
                ? own
                : Optional.of(new Price(SUGGESTED_INR_PAISE_PER_KWH, true));
    }

    @Transactional
    void set(UUID userId, long perKwh, String currency) {
        jdbc.sql("""
                        insert into billing.electricity_prices (user_id, paise_per_kwh, currency, updated_at)
                        values (:user, :perKwh, :currency, :now)
                        on conflict (user_id) do update
                        set paise_per_kwh = excluded.paise_per_kwh, currency = excluded.currency,
                            updated_at = excluded.updated_at
                        """)
                .param("user", userId)
                .param("perKwh", perKwh)
                .param("currency", currency)
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
    }

    /** Watt-minutes for the work: what was measured, the assumption where it wasn't, and the rest of the laptop. */
    static long wattMinutes(EarningDetails.Drawn drawn) {
        return drawn.gpuWattMinutes()
                + drawn.unmeasured() * ASSUMED_GPU_WATTS
                + (drawn.minutes() + drawn.unmeasured()) * REST_OF_LAPTOP_WATTS;
    }

    /** What it cost at {@code perKwh} minor units a unit, to the nearest minor unit. */
    static long cost(EarningDetails.Drawn drawn, long perKwh) {
        return Math.floorDiv(
                Math.addExact(Math.multiplyExact(wattMinutes(drawn), perKwh), WATT_MINUTES_PER_KWH / 2),
                WATT_MINUTES_PER_KWH);
    }

    /** Our share on top of what a host earned: the earnings are what's left of the renter's price after it. */
    static long fee(long earned, int commissionPercent) {
        int rest = 100 - commissionPercent;
        return rest <= 0
                ? 0
                : Math.floorDiv(Math.addExact(Math.multiplyExact(earned, commissionPercent), rest / 2), rest);
    }
}
