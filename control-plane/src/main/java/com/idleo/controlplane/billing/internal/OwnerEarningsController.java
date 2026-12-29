package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.billing.EarningDetails;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What a person has earned across every machine they own (ADR 0023), read only from the ledger's {@code host_payable}
 * entries, so it always matches the ledger and a lost-time giveback is a negative entry. Weeks run Monday to Sunday and
 * days end at midnight, in the owner's own time zone (ADR 0066). What payouts move isn't earning and isn't listed here: the payouts module's
 * {@code /v1/payouts} shows them (ADR 0040). A refund to a renter of earnings already paid out is labelled as recovered.
 */
@RestController
class OwnerEarningsController {

    static final String GIVEN_BACK = "Given back for lost time";
    static final String REFUNDED = "Refunded to renter";

    private final HostOwners owners;
    private final OwnerEarningsQueries queries;
    private final EarningDetails details;
    private final PayoutHoldService holds;
    private final Clawbacks clawbacks;
    private final Clock clock;

    private final AccountProfiles profiles;

    OwnerEarningsController(
            HostOwners owners,
            OwnerEarningsQueries queries,
            EarningDetails details,
            PayoutHoldService holds,
            Clawbacks clawbacks,
            Clock clock,
            AccountProfiles profiles) {
        this.profiles = profiles;
        this.clawbacks = clawbacks;
        this.owners = owners;
        this.queries = queries;
        this.details = details;
        this.holds = holds;
        this.clock = clock;
    }

    /** One day of the bar chart: the calendar date where the owner is and what was earned on it, less what was given back. */
    record EarningsDay(LocalDate date, long earnedPaise) {}

    /** One machine's total, less what was given back; {@code removed} ones are kept for the total's sake. */
    record EarningsMachine(UUID hostId, String name, boolean removed, long earnedPaise) {}

    /**
     * One ledger entry.
     *
     * @param amountPaise what it added to the host's earnings; negative for time given back or a refund
     * @param label what to call it: the service's name, {@code Given back for lost time}, {@code Refunded to renter}, or
     *     for earnings already paid out, {@code Recovered: refund for session 0193ab4c on 12 Nov}
     * @param serviceName the service, when the session's template is still in the catalog
     * @param minutes the minutes it was for (given back, for a giveback); 0 when not known, and for a refund
     * @param kind {@code session_earning}, {@code lost_minutes_refunded}, {@code refunded_to_renter} or {@code
     *     recovered_after_payout}
     * @param sessionId the session it came from, which carries no one's identity
     * @param payoutHeld a report about the session is open, so what it earned is held from payout until it's resolved
     *     (ADR 0028)
     */
    record EarningsEntry(
            UUID id,
            UUID hostId,
            String machineName,
            String kind,
            String label,
            @Nullable String serviceName,
            int minutes,
            long amountPaise,
            UUID sessionId,
            boolean payoutHeld,
            Instant createdAt) {}

    record EarningsPage(
            List<EarningsEntry> entries, @Nullable String nextCursor) {}

    /**
     * @param totalPaise earned in all
     * @param weekStartsAt this week's Monday, midnight where the owner is
     * @param weekPaise earned since then
     * @param minutesRentedThisWeek minutes paid for since then, less minutes given back
     * @param days the last 7 days, oldest first, today last
     * @param weeks the last {@value #WEEKS} weeks from Monday, oldest first, this week last (ADR 0058)
     * @param payoutsStart how payouts are made: {@code weekly}, every Monday (ADR 0040)
     * @param busy the last {@value #BUSY_DAYS} days, oldest first, today last
     */
    record OwnerEarnings(
            long totalPaise,
            Instant weekStartsAt,
            long weekPaise,
            long minutesRentedThisWeek,
            List<EarningsDay> days,
            List<EarningsMachine> machines,
            EarningsPage history,
            String payoutsStart,
            List<EarningsWeek> weeks,
            long todayPaise,
            long monthPaise,
            EarningsMinutes rented,
            List<EarningsBusyDay> busy) {}

    /** Minutes paid for, less those given back: today, this week from Monday, this month and in all. */
    record EarningsMinutes(long today, long week, long month, long all) {}

    /** A day's rented minutes and the GPU's average use in them; null where no minute said. */
    record EarningsBusyDay(
            LocalDate date, long rentedMinutes, @Nullable Integer gpuPct) {}

    /** A week from Monday, midnight where the owner is, and what was earned in it. */
    record EarningsWeek(Instant startsAt, long earnedPaise) {}

    static final int WEEKS = 8;
    static final int BUSY_DAYS = 30;

    @NeedsKeyScope(KeyScope.BILLING_READ)
    @GetMapping("/v1/earnings")
    OwnerEarnings get(
            @AuthenticationPrincipal CurrentUser user,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(defaultValue = "" + LedgerPages.DEFAULT_PAGE) int limit) {
        if (limit < 1 || limit > LedgerPages.MAX_PAGE) {
            throw ApiProblem.invalid("limit", "must be from 1 to " + LedgerPages.MAX_PAGE + ".");
        }
        var machines = owners.ownedBy(user.id());
        var hostIds = machines.stream().map(HostOwners.OwnedHost::id).toList();
        var now = Instant.now(clock);
        var zone = profiles.of(user.id()).zone();
        var today = now.atZone(zone).toLocalDate();
        var weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        var weekStartsAt = weekStart.atStartOfDay(zone).toInstant();
        var firstDay = today.minusDays(6);
        var dayStartsAt = today.atStartOfDay(zone).toInstant();
        var tomorrow = today.plusDays(1).atStartOfDay(zone).toInstant();
        var monthStartsAt = today.withDayOfMonth(1).atStartOfDay(zone).toInstant();
        var busyFrom = today.minusDays(BUSY_DAYS - 1);
        var names = new java.util.HashMap<UUID, String>();
        machines.forEach(machine -> names.put(machine.id(), machine.name()));
        if (hostIds.isEmpty()) {
            return new OwnerEarnings(
                    0,
                    weekStartsAt,
                    0,
                    0,
                    days(firstDay, Map.of()),
                    List.of(),
                    new EarningsPage(List.of(), null),
                    "weekly",
                    weeks(weekStart, Map.of(), zone),
                    0,
                    0,
                    new EarningsMinutes(0, 0, 0, 0),
                    busy(busyFrom, Map.of()));
        }
        var totals = queries.totals(hostIds);
        var minutes = details.minutes(hostIds, dayStartsAt, weekStartsAt, monthStartsAt);
        var page = history(hostIds, names, cursor, limit, zone);
        return new OwnerEarnings(
                totals.values().stream().mapToLong(Long::longValue).sum(),
                weekStartsAt,
                queries.between(
                        hostIds,
                        weekStartsAt,
                        weekStartsAt.atZone(zone).plusDays(7).toInstant()),
                minutes.week(),
                days(
                        firstDay,
                        queries.perDay(hostIds, firstDay.atStartOfDay(zone).toInstant(), zone.getId())),
                machines.stream()
                        .filter(machine -> !machine.removed() || totals.containsKey(machine.id()))
                        .map(machine -> new EarningsMachine(
                                machine.id(), machine.name(), machine.removed(), totals.getOrDefault(machine.id(), 0L)))
                        .toList(),
                page,
                "weekly",
                weeks(
                        weekStart,
                        queries.perDay(
                                hostIds,
                                weekStart
                                        .minusWeeks(WEEKS - 1)
                                        .atStartOfDay(zone)
                                        .toInstant(),
                                zone.getId()),
                        zone),
                queries.between(hostIds, dayStartsAt, tomorrow),
                queries.between(hostIds, monthStartsAt, tomorrow),
                new EarningsMinutes(minutes.today(), minutes.week(), minutes.month(), minutes.all()),
                busy(busyFrom, details.busy(hostIds, busyFrom.atStartOfDay(zone).toInstant(), zone)));
    }

    private static List<EarningsBusyDay> busy(LocalDate first, Map<LocalDate, EarningDetails.Busy> found) {
        var days = new ArrayList<EarningsBusyDay>();
        for (int i = 0; i < BUSY_DAYS; i++) {
            var date = first.plusDays(i);
            var day = found.get(date);
            days.add(new EarningsBusyDay(date, day == null ? 0 : day.minutes(), day == null ? null : day.avgGpuPct()));
        }
        return days;
    }

    /** The last {@value #WEEKS} weeks to the one starting {@code thisWeek}, each the sum of its days. */
    private static List<EarningsWeek> weeks(LocalDate thisWeek, Map<LocalDate, Long> earned, ZoneId zone) {
        var weeks = new ArrayList<EarningsWeek>();
        for (int back = WEEKS - 1; back >= 0; back--) {
            var start = thisWeek.minusWeeks(back);
            long sum = 0;
            for (int day = 0; day < 7; day++) {
                sum += earned.getOrDefault(start.plusDays(day), 0L);
            }
            weeks.add(new EarningsWeek(start.atStartOfDay(zone).toInstant(), sum));
        }
        return weeks;
    }

    private static final java.time.format.DateTimeFormatter DAY_MONTH =
            java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH);

    /** "Recovered: refund for session 0193ab4c on 12 Nov": a session by its id's first 8 characters, the day where the owner is. */
    static String recovered(UUID sessionId, Instant at, ZoneId zone) {
        return "Recovered: refund for session " + sessionId.toString().substring(0, 8) + " on "
                + DAY_MONTH.format(at.atZone(zone));
    }

    private static List<EarningsDay> days(LocalDate first, Map<LocalDate, Long> earned) {
        var days = new ArrayList<EarningsDay>();
        for (int i = 0; i < 7; i++) {
            var date = first.plusDays(i);
            days.add(new EarningsDay(date, earned.getOrDefault(date, 0L)));
        }
        return days;
    }

    private EarningsPage history(
            List<UUID> hostIds, Map<UUID, String> names, @Nullable String cursor, int limit, ZoneId zone) {
        var after = cursor == null ? null : LedgerPages.Cursor.decode(cursor);
        var rows = queries.page(hostIds, after, limit + 1);
        var shown = rows.size() > limit ? rows.subList(0, limit) : rows;
        var found = details.of(shown.stream()
                .map(entry -> new EarningDetails.Key(entry.txnId(), entry.hostId()))
                .distinct()
                .toList());
        var held = holds.held(
                shown.stream().map(OwnerEarningsQueries.Entry::refId).distinct().toList());
        var clawed = clawbacks.byCause(shown.stream()
                .filter(entry -> entry.refType().equals(SessionRefundService.REFUND_REF))
                .map(OwnerEarningsQueries.Entry::txnId)
                .distinct()
                .toList());
        var entries = shown.stream()
                .map(entry -> {
                    var detail = found.get(new EarningDetails.Key(entry.txnId(), entry.hostId()));
                    var service = detail == null ? null : detail.serviceName();
                    var clawback = clawed.get(List.of(entry.txnId(), entry.hostId()));
                    var label = clawback != null
                            ? recovered(entry.refId(), entry.createdAt(), zone)
                            : switch (entry.refType()) {
                                case SessionChargeService.REFUND_REF -> GIVEN_BACK;
                                case SessionRefundService.REFUND_REF -> REFUNDED;
                                default -> service == null ? "Session" : service;
                            };
                    return new EarningsEntry(
                            entry.id(),
                            entry.hostId(),
                            names.getOrDefault(entry.hostId(), "Removed laptop"),
                            clawback != null ? "recovered_after_payout" : HostEarningsController.kind(entry.refType()),
                            label,
                            service,
                            detail == null ? 0 : detail.minutes(),
                            entry.amountPaise(),
                            entry.refId(),
                            held.contains(entry.refId()),
                            entry.createdAt());
                })
                .toList();
        var last = shown.isEmpty() ? null : shown.getLast();
        return new EarningsPage(
                entries, rows.size() > limit ? new LedgerPages.Cursor(last.createdAt(), last.id()).encode() : null);
    }
}
