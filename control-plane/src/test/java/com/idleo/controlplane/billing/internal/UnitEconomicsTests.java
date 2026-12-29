package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.billing.CostMeter.Usage;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The profit report's arithmetic (ADR 0100), by table. All money is paise. */
class UnitEconomicsTests {

    /** ₹1.28 a GB-month, ₹382.50 a million writes, ₹34 a thousand emails, 2% and 18% GST on it. */
    private static final UnitEconomics.Prices PRICES = new UnitEconomics.Prices(128, 38_250, 3_400, 200, 1_800);

    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);

    private static UnitEconomics.Session session(
            long charged, long free, long bought, Usage usage, UnitEconomics.Slice... slices) {
        return new UnitEconomics.Session(
                UUID.randomUUID(), "Fine-tune a model", List.of(slices), charged, 0, free, bought, 0, usage);
    }

    /**
     * An hour at ₹2.40: the host has ₹1.92. Storage 3 GB for 30 days is 384 paise; 2 emails are 6.8 paise; the fee is
     * 2.36% of what was bought.
     */
    @ParameterizedTest(name = "charged {0}, free {1}: paid {2}, fee {3}, left {4}")
    @CsvSource({
        // charged, free drawn, renters paid, fee, left
        "240,   0, 240, 6, -349",
        "240, 240,   0, 0, -583",
        "240, 120, 120, 3, -466",
    })
    void freeCreditIsNotIncomeAndOnlyBoughtCreditPaysAFee(long charged, long free, long paid, long fee, long left) {
        var usage = new Usage(3_000_000_000L * 30, 0, 2);
        var report = UnitEconomics.of(
                List.of(session(charged, free, charged - free, usage, new UnitEconomics.Slice(FIRST, "RTX", 60, 192))),
                PRICES);

        var total = report.total();
        assertThat(total.renterPaidPaise()).isEqualTo(paid);
        assertThat(total.freeCreditPaise()).isEqualTo(free);
        assertThat(total.hostsPaise()).isEqualTo(192);
        assertThat(total.oursPaise()).isEqualTo(charged - 192);
        assertThat(total.storagePaise()).isEqualTo(384);
        assertThat(total.emailPaise()).isEqualTo(7);
        assertThat(total.paymentFeesPaise()).isEqualTo(fee);
        assertThat(total.leftPaise()).isEqualTo(left);
        assertThat(total.leftPaise())
                .isEqualTo(paid - 192 - total.storagePaise() - total.emailPaise() - total.paymentFeesPaise());
    }

    /** With a GSTIN, 18% is owed on every session; on the part free credit paid for, no one paid it to us. */
    @ParameterizedTest(name = "free {0}, bought {1}: GST on free {2}, left {3}")
    @CsvSource({
        // free drawn, bought drawn (both with GST), GST we pay, left (before fees: none are typed here)
        "  0, 236,  0,    8",
        "236,   0, 36, -228",
        "118, 118, 18, -110",
    })
    void theGstOwedOnFreeCreditIsOurCost(long free, long bought, long gst, long left) {
        var taxed = new UnitEconomics.Session(
                UUID.randomUUID(),
                null,
                List.of(new UnitEconomics.Slice(FIRST, "RTX", 60, 192)),
                200,
                0,
                free,
                bought,
                36,
                Usage.NONE);

        var total = UnitEconomics.of(List.of(taxed), new UnitEconomics.Prices(0, 0, 0, 0, 0))
                .total();

        assertThat(total.gstOnFreePaise()).isEqualTo(gst);
        assertThat(total.leftPaise()).isEqualTo(left);
    }

    @Test
    void aSessionOnTwoLaptopsIsSharedByWhatEachEarnedAndEveryBreakdownAddsUp() {
        var moved = session(
                1_001,
                300,
                701,
                new Usage(0, 1_000, 3),
                new UnitEconomics.Slice(FIRST, "RTX 4060", 10, 534),
                new UnitEconomics.Slice(SECOND, "RTX 4090", 5, 266));
        var other = new UnitEconomics.Session(
                UUID.randomUUID(),
                null,
                List.of(new UnitEconomics.Slice(FIRST, "RTX 4060", 7, 41)),
                52,
                10,
                0,
                52,
                0,
                Usage.NONE);

        var report = UnitEconomics.of(List.of(moved, other), PRICES);

        var total = report.total();
        assertThat(total.sessions()).isEqualTo(2);
        assertThat(total.minutes()).isEqualTo(22);
        assertThat(total.chargedPaise()).isEqualTo(1_053);
        assertThat(total.hostsPaise()).isEqualTo(841);
        for (var lines : List.of(report.byGpu(), report.byHost(), report.byService())) {
            assertThat(lines.stream()
                            .mapToLong(UnitEconomics.Line::chargedPaise)
                            .sum())
                    .isEqualTo(total.chargedPaise());
            assertThat(lines.stream()
                            .mapToLong(UnitEconomics.Line::freeCreditPaise)
                            .sum())
                    .isEqualTo(total.freeCreditPaise());
            assertThat(lines.stream().mapToLong(UnitEconomics.Line::hostsPaise).sum())
                    .isEqualTo(total.hostsPaise());
            assertThat(lines.stream().mapToLong(UnitEconomics.Line::minutes).sum())
                    .isEqualTo(total.minutes());
        }
        assertThat(report.byHost())
                .extracting(UnitEconomics.Line::key, UnitEconomics.Line::sessions, UnitEconomics.Line::hostsPaise)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(FIRST.toString(), 2L, 575L),
                        org.assertj.core.groups.Tuple.tuple(SECOND.toString(), 1L, 266L));
        assertThat(report.byService()).extracting(UnitEconomics.Line::key).containsExactly("Fine-tune a model", "");
    }

    @ParameterizedTest(name = "₹{0} paise fixed, {1} left over {2} minutes: {3} hours")
    @CsvSource({
        // ₹7,300 at 48 paise an hour and at 504: 15,209 and 1,449 hours.
        "730000, 48, 60, 15209",
        "730000, 504, 60, 1449",
        "1000, 100, 120, 20",
        "1000, 0, 60, ",
        "1000, -5, 60, ",
        "1000, 5, 0, ",
    })
    void theHoursThatPayTheFixedCosts(long fixed, long left, long minutes, Long hours) {
        assertThat(UnitEconomics.hoursToCover(fixed, left, minutes)).isEqualTo(hours);
    }

    @Test
    void costsNoSessionPaysAreCountedAtTheirPrice() {
        assertThat(UnitEconomics.countedCost(
                        Map.of("email", 500L, "payout", 3L, "upi-check", 2L),
                        Map.of("email-thousand", 3_400L, "payout", 590L, "upi-check", 354L)))
                .containsOnly(Map.entry("email", 1_700L), Map.entry("payout", 1_770L), Map.entry("upi-check", 708L));
    }
}
