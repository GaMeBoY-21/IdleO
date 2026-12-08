package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.AccountProfile;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

/**
 * The week and the month the IdleO window's earnings are summed over: India's calendar, a week from Monday, a month from
 * the 1st, the same days as the web app's Earnings.
 */
class HostEarningsPeriodsTests {

    private static final java.time.ZoneId IST = AccountProfile.INDIA.zone();

    private static Instant ist(String dateTime) {
        return java.time.LocalDateTime.parse(dateTime).atZone(IST).toInstant();
    }

    private static ZonedDateTime inIst(Instant instant) {
        return instant.atZone(IST);
    }

    @Test
    void aWeekRunsFromMondayMidnightInIndia() {
        // Thursday 9 October 2025, 14:23 in India.
        var periods = HostEarningsService.Periods.of(ist("2025-10-09T14:23:00"), AccountProfile.INDIA.zone());
        assertThat(inIst(periods.weekStart()).toString()).startsWith("2025-10-06T00:00");
        assertThat(inIst(periods.weekEnd()).toString()).startsWith("2025-10-13T00:00");
    }

    @Test
    void mondayJustAfterMidnightIsTheStartOfANewWeekAndSundayNightIsTheEndOfTheOldOne() {
        var monday = HostEarningsService.Periods.of(ist("2025-10-13T00:00:01"), AccountProfile.INDIA.zone());
        assertThat(inIst(monday.weekStart()).toString()).startsWith("2025-10-13T00:00");
        var sunday = HostEarningsService.Periods.of(ist("2025-10-12T23:59:59"), AccountProfile.INDIA.zone());
        assertThat(inIst(sunday.weekStart()).toString()).startsWith("2025-10-06T00:00");
        assertThat(sunday.weekEnd()).isEqualTo(monday.weekStart());
    }

    @Test
    void theIstDayDecidesNotUtc() {
        // 20:00 UTC on Sunday the 12th is 01:30 on Monday the 13th in India: the new week.
        var periods =
                HostEarningsService.Periods.of(Instant.parse("2025-10-12T20:00:00Z"), AccountProfile.INDIA.zone());
        assertThat(inIst(periods.weekStart()).toString()).startsWith("2025-10-13T00:00");
    }

    /** The week Europe's clocks go back is an hour longer, and the one they go forward an hour shorter: none is counted twice. */
    @Test
    void aWeekWithAClockChangeStillRunsFromMidnightToMidnight() {
        var berlin = ZoneId.of("Europe/Berlin");
        var longer = HostEarningsService.Periods.of(
                Instant.parse("2026-10-25T23:30:00Z").minusSeconds(7200), berlin);
        assertThat(longer.weekStart()).isEqualTo("2026-10-18T22:00:00Z");
        assertThat(longer.weekEnd()).isEqualTo("2026-10-25T23:00:00Z");
        var after = HostEarningsService.Periods.of(Instant.parse("2026-10-25T23:00:00Z"), berlin);
        assertThat(after.weekStart()).isEqualTo(longer.weekEnd());
        var shorter = HostEarningsService.Periods.of(Instant.parse("2026-03-29T12:00:00Z"), berlin);
        assertThat(shorter.weekStart()).isEqualTo("2026-03-22T23:00:00Z");
        assertThat(shorter.weekEnd()).isEqualTo("2026-03-29T22:00:00Z");
        var month = HostEarningsService.Periods.of(Instant.parse("2026-10-31T22:59:00Z"), berlin);
        assertThat(month.monthStart()).isEqualTo("2026-09-30T22:00:00Z");
        assertThat(month.monthEnd()).isEqualTo("2026-10-31T23:00:00Z");
    }

    /** A session from before midnight to after it is two days' where its host is, whatever day its renter is in. */
    @Test
    void midnightIsTheHostsOwn() {
        var before = Instant.parse("2026-10-11T21:59:30Z");
        var berlin = ZoneId.of("Europe/Berlin");
        assertThat(HostEarningsService.Periods.of(before, berlin).weekEnd())
                .isEqualTo(HostEarningsService.Periods.of(before.plusSeconds(60), berlin)
                        .weekStart());
        assertThat(HostEarningsService.Periods.of(before, ZoneId.of("America/New_York")))
                .isEqualTo(HostEarningsService.Periods.of(before.plusSeconds(60), ZoneId.of("America/New_York")));
    }

    @Test
    void aMonthRunsFromTheFirstAndWrapsTheYear() {
        var october = HostEarningsService.Periods.of(ist("2025-10-31T23:59:00"), AccountProfile.INDIA.zone());
        assertThat(inIst(october.monthStart()).toString()).startsWith("2025-10-01T00:00");
        assertThat(inIst(october.monthEnd()).toString()).startsWith("2025-11-01T00:00");
        var december = HostEarningsService.Periods.of(ist("2025-12-15T10:00:00"), AccountProfile.INDIA.zone());
        assertThat(inIst(december.monthEnd()).toString()).startsWith("2026-01-01T00:00");
    }
}
