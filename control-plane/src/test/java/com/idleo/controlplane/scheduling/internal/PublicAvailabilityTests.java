package com.idleo.controlplane.scheduling.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.TestRates;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What a visitor may be told (ADR 0029), without a server: the three-host rule, the typical range, the minute's cache. */
class PublicAvailabilityTests {

    private static final SchedulingProperties SCHEDULING = new SchedulingProperties(
            Duration.ofSeconds(10),
            3,
            Duration.ofSeconds(1),
            Duration.ofSeconds(5),
            Duration.ofMinutes(10),
            Duration.ZERO,
            Map.of(
                    4, new SchedulingProperties.BandDefault(4, 7),
                    6, new SchedulingProperties.BandDefault(6, 11),
                    8, new SchedulingProperties.BandDefault(8, 14),
                    12, new SchedulingProperties.BandDefault(12, 20),
                    16, new SchedulingProperties.BandDefault(16, 28),
                    24, new SchedulingProperties.BandDefault(24, 42)));

    private static List<PublicAvailability.PublicClassAvailability> rows(Map<Integer, List<Integer>> prices) {
        var hourly = new java.util.HashMap<Integer, List<HourlyPrice>>();
        prices.forEach(
                (gb, all) -> hourly.put(gb, all.stream().map(TestRates::inr).toList()));
        return PublicAvailability.rows(hourly, SCHEDULING, TestRates.india().quote());
    }

    @Test
    void everyClassHasARowAndAnEmptyOneIsOffline() {
        var rows = rows(Map.of());

        assertThat(rows)
                .extracting(PublicAvailability.PublicClassAvailability::gpuMemoryGb)
                .containsExactly(4, 6, 8, 12, 16, 24);
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.online()).isFalse();
            assertThat(row.livePricePaisePerHour()).isNull();
        });
    }

    @Test
    void oneOrTwoHostsAreOnlineButTheirPricesAreNotShown() {
        var rows = rows(Map.of(12, List.of(10), 16, List.of(20, 30)));

        assertThat(rows.get(3).online()).isTrue();
        assertThat(rows.get(3).livePricePaisePerHour()).isNull();
        assertThat(rows.get(4).online()).isTrue();
        assertThat(rows.get(4).livePricePaisePerHour()).isNull();
        // What is shown instead is the class's typical range, from configuration, an hour.
        assertThat(rows.get(3).typicalPricePaisePerHour())
                .isEqualTo(new PublicAvailability.HourlyPriceRange(720, 1_200));
    }

    @Test
    void fromThreeHostsTheLivePriceRangeAnHourAppears() {
        var rows = rows(Map.of(12, List.of(12, 18, 15)));

        assertThat(rows.get(3).livePricePaisePerHour()).isEqualTo(new PublicAvailability.HourlyPriceRange(720, 1_080));
    }

    @Test
    void aCardBelongsToTheLargestClassItsMemoryCovers() {
        assertThat(PublicAvailability.classOf(8_188)).isEqualTo(8);
        assertThat(PublicAvailability.classOf(12_282)).isEqualTo(12);
        assertThat(PublicAvailability.classOf(24_564)).isEqualTo(24);
        assertThat(PublicAvailability.classOf(2_048))
                .as("too small for any session")
                .isNull();
    }

    @Test
    void theAnswerIsWorkedOutOnceAMinute() {
        var candidates = mock(CandidateFinder.class);
        when(candidates.look()).thenReturn(List.of());
        var now = new Instant[] {Instant.parse("2026-10-13T10:00:00Z")};
        var clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now[0];
            }
        };
        var ran = new long[] {41};
        var availability = new PublicAvailability(
                candidates, SCHEDULING, new PublicSiteProperties(10_000L), () -> ran[0]++, clock, TestRates.none());

        var first = availability.get(Paise.INR);
        now[0] = now[0].plusSeconds(59);
        assertThat(availability.get(Paise.INR)).isSameAs(first);
        now[0] = now[0].plusSeconds(1);
        var later = availability.get(Paise.INR);

        assertThat(later).isNotSameAs(first);
        assertThat(later.startingCreditPaise()).isEqualTo(10_000L);
        verify(candidates, times(2)).look();
        assertThat(first.sessionsRun()).isEqualTo(41);
        assertThat(later.sessionsRun())
                .as("counted again only after ten minutes")
                .isEqualTo(41);
        now[0] = now[0].plus(PublicAvailability.COUNT_TTL);
        assertThat(availability.get(Paise.INR).sessionsRun()).isEqualTo(42);
    }
}
