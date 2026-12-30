package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.billing.EarningDetails.Drawn;
import org.junit.jupiter.api.Test;

/** The money line a host owner reads: earned, less our share, less tax, less electricity, is what's left. */
class ElectricityTests {

    @Test
    void theLineAddsUpFromWhatTheHostEarnedAndWhatTheLaptopDrew() {
        // An hour's work: 45 measured minutes at 95 W and 15 that didn't say their power.
        var drawn = new Drawn(45 * 95, 45, 15);

        // 4,275 measured, 15 × 80 assumed, and 60 × 40 for the rest of the laptop: 7,875 watt-minutes.
        assertThat(Electricity.wattMinutes(drawn)).isEqualTo(7_875);
        // At ₹8 a unit: 7,875 / 60,000 kWh × 800 paise = 105 paise.
        assertThat(Electricity.cost(drawn, 800)).isEqualTo(105);
        assertThat(Electricity.cost(Drawn.NOTHING, 800)).isZero();

        long earned = 4_000; // ₹40, the host's 80% of ₹50
        long fee = Electricity.fee(earned, 20);
        assertThat(fee).isEqualTo(1_000);
        assertThat(earned + fee).isEqualTo(5_000);
        // Time given back shows as less earned, and our share goes back with it.
        assertThat(Electricity.fee(-400, 20)).isEqualTo(-100);
        assertThat(Electricity.fee(earned, 100)).isZero();
    }
}
