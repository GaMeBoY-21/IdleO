package com.idleo.controlplane.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Monday at 10:00 where the host is, through the weeks their clocks change (ADR 0066): one payday a week, never two or none. */
class PaydaysTests {

    private final Paydays paydays = new Paydays("0 0 10 * * MON");

    @ParameterizedTest
    @CsvSource({
        // Europe's clocks go back on Sunday 25 October 2026, and forward on Sunday 28 March 2027.
        "Europe/Berlin, 2026-10-19T08:00:00Z, 2026-10-26T09:00:00Z, 2026-11-02T09:00:00Z",
        "Europe/Berlin, 2027-03-22T09:00:00Z, 2027-03-29T08:00:00Z, 2027-04-05T08:00:00Z",
        "America/New_York, 2026-10-26T14:00:00Z, 2026-11-02T15:00:00Z, 2026-11-09T15:00:00Z",
        "Australia/Sydney, 2026-09-28T00:00:00Z, 2026-10-04T23:00:00Z, 2026-10-11T23:00:00Z",
        "Asia/Kolkata, 2026-10-19T04:30:00Z, 2026-10-26T04:30:00Z, 2026-11-02T04:30:00Z",
        "Pacific/Kiritimati, 2026-10-18T20:00:00Z, 2026-10-25T20:00:00Z, 2026-11-01T20:00:00Z"
    })
    void areOneAWeekThroughAClockChange(String zone, Instant first, Instant second, Instant third) {
        var where = ZoneId.of(zone);
        assertThat(paydays.next(first, where)).isEqualTo(second);
        assertThat(paydays.next(second, where)).isEqualTo(third);
        assertThat(paydays.last(first, where)).isEqualTo(first);
        assertThat(paydays.last(second.minusSeconds(1), where)).isEqualTo(first);
        assertThat(paydays.last(second, where)).isEqualTo(second);
        assertThat(paydays.last(third.minusSeconds(1), where)).isEqualTo(second);
    }
}
