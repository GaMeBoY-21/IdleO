package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Csv;
import com.idleo.controlplane.Matches;
import com.idleo.controlplane.NoContactDetails;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Whether we earn (ADR 0100): for a period of days in India, what sessions charged, what of it was money, the hosts'
 * share, what each cost us, and what's left, per session and per GPU-hour; then the fixed costs and the hours that would
 * pay them.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/admin/v1/unit-economics")
class AdminUnitEconomicsController {

    private static final int MOST_DAYS = 366;
    private static final String PRICES =
            "storage-gb-month|storage-million-writes|email-thousand|payment-fee-bps|payment-fee-gst-bps|payout"
                    + "|upi-check|pan-check";

    private final UnitEconomicsQueries queries;
    private final CostBook book;
    private final AuditTrail audit;
    private final JdbcClient jdbc;
    private final Clock clock;

    AdminUnitEconomicsController(
            UnitEconomicsQueries queries, CostBook book, AuditTrail audit, JdbcClient jdbc, Clock clock) {
        this.queries = queries;
        this.book = book;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * One line, in paise.
     *
     * @param key the GPU model, the laptop's id or the service's name; empty in the total, or where it isn't known
     * @param renterPaidPaise what was paid with bought credit: free credit isn't income
     * @param leftPaise renters' money less the hosts' share, storage, email and payment fees
     */
    record EarningsLine(
            String key,
            long sessions,
            long minutes,
            long chargedPaise,
            long freeCreditPaise,
            long renterPaidPaise,
            long refundedPaise,
            long hostsPaise,
            long oursPaise,
            long storagePaise,
            long emailPaise,
            long paymentFeesPaise,
            long gstOnFreePaise,
            long leftPaise,
            @Nullable Long leftPerSessionPaise,
            @Nullable Long leftPerGpuHourPaise) {

        static EarningsLine of(UnitEconomics.Line line) {
            return new EarningsLine(
                    line.key(),
                    line.sessions(),
                    line.minutes(),
                    line.chargedPaise(),
                    line.freeCreditPaise(),
                    line.renterPaidPaise(),
                    line.refundedPaise(),
                    line.hostsPaise(),
                    line.oursPaise(),
                    line.storagePaise(),
                    line.emailPaise(),
                    line.paymentFeesPaise(),
                    line.gstOnFreePaise(),
                    line.leftPaise(),
                    line.leftPerSessionPaise(),
                    line.leftPerGpuHourPaise());
        }
    }

    /** A cost no one session pays: its price's name, how many, and what they came to. */
    record EarningsPeriodCost(String price, long count, long paise) {}

    record EarningsFixedCost(String item, long amountPaise, String note, UUID setBy, Instant setAt) {}

    /** @param setBy null for the figure the release began with */
    record EarningsPrice(
            String price, long value, String note, @Nullable UUID setBy, Instant setAt) {}

    /**
     * The report.
     *
     * @param afterPeriodCostsPaise the total left, less the costs no session pays
     * @param fixedMonth the latest month up to the period's end with fixed costs typed
     * @param gpuHoursToCover the GPU-hours a month that pay that month's fixed costs at what this period left an hour;
     *     null when none typed, or an hour leaves nothing
     * @param feeSource {@code settlements} when the payment fee comes from what Razorpay settled, {@code assumed} until
     *     it has settled anything
     */
    record EarningsReport(
            LocalDate from,
            LocalDate to,
            EarningsLine total,
            List<EarningsLine> byGpu,
            List<EarningsLine> byHost,
            List<EarningsLine> byService,
            long otherCurrencySessions,
            List<EarningsPeriodCost> periodCosts,
            long afterPeriodCostsPaise,
            @Nullable String fixedMonth,
            List<EarningsFixedCost> fixed,
            long fixedTotalPaise,
            @Nullable Long marginPerGpuHourPaise,
            @Nullable Long gpuHoursToCover,

            @Schema(allowableValues = {"settlements", "assumed"})
            String feeSource,

            List<EarningsPrice> prices) {}

    record EarningsPriceRequest(
            @NotBlank @Matches(PRICES) String price,

            @Min(0) @Max(100_000_000) long value,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String note) {}

    record EarningsFixedCostRequest(
            @NotBlank @Matches("20[0-9]{2}-(0[1-9]|1[0-2])") String month,

            @NotBlank @Size(min = 2, max = 60) @NoContactDetails
            String item,

            @Min(0) @Max(10_000_000_000L) long amountPaise,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String note) {}

    @RequiresPermission(AdminPermission.MONEY_READ)
    @GetMapping
    EarningsReport report(
            @RequestParam(required = false) @Nullable String from,
            @RequestParam(required = false) @Nullable String to) {
        var until = date("to", to, LocalDate.ofInstant(clock.instant(), Periods.INDIA));
        var since = date("from", from, until.minusDays(29));
        if (since.isAfter(until) || ChronoUnit.DAYS.between(since, until) >= MOST_DAYS) {
            throw ApiProblem.invalid("from", "Choose a period of up to a year, its first day first.");
        }
        var figures = queries.of(since, until);
        var total = figures.report().total();
        long after = total.leftPaise()
                - figures.periodCosts().stream()
                        .mapToLong(UnitEconomicsQueries.PeriodCost::paise)
                        .sum();
        long fixed = figures.fixed().stream()
                .mapToLong(CostBook.FixedCost::amountPaise)
                .sum();
        return new EarningsReport(
                since,
                until,
                EarningsLine.of(total),
                figures.report().byGpu().stream().map(EarningsLine::of).toList(),
                figures.report().byHost().stream().map(EarningsLine::of).toList(),
                figures.report().byService().stream().map(EarningsLine::of).toList(),
                figures.otherCurrencySessions(),
                figures.periodCosts().stream()
                        .map(cost -> new EarningsPeriodCost(cost.price(), cost.count(), cost.paise()))
                        .toList(),
                after,
                figures.fixedMonth() == null ? null : figures.fixedMonth().toString(),
                figures.fixed().stream()
                        .map(cost -> new EarningsFixedCost(
                                cost.item(), cost.amountPaise(), cost.note(), cost.setBy(), cost.setAt()))
                        .toList(),
                fixed,
                total.minutes() == 0 ? null : Math.floorDiv(after * 60, total.minutes()),
                fixed == 0 ? null : UnitEconomics.hoursToCover(fixed, after, total.minutes()),
                figures.feeMetered() ? "settlements" : "assumed",
                figures.prices().stream()
                        .map(price -> new EarningsPrice(
                                price.price(), price.value(), price.note(), price.setBy(), price.setAt()))
                        .toList());
    }

    /** The report's lines as a spreadsheet: the total, then by GPU model, laptop and service, in paise. */
    @RequiresPermission(AdminPermission.MONEY_READ)
    @GetMapping("/csv")
    @ApiResponse(responseCode = "200", description = "The CSV", content = @Content(mediaType = "text/csv"))
    void csv(
            @RequestParam(required = false) @Nullable String from,
            @RequestParam(required = false) @Nullable String to,
            @Parameter(hidden = true) HttpServletResponse response)
            throws IOException {
        var report = report(from, to);
        var out = new StringBuilder(Csv.line(
                "by",
                "key",
                "sessions",
                "minutes",
                "charged_paise",
                "free_credit_paise",
                "renter_paid_paise",
                "refunded_paise",
                "hosts_paise",
                "ours_paise",
                "storage_paise",
                "email_paise",
                "payment_fees_paise",
                "gst_on_free_paise",
                "left_paise",
                "left_per_session_paise",
                "left_per_gpu_hour_paise"));
        line(out, "total", report.total());
        report.byGpu().forEach(line -> line(out, "gpu", line));
        report.byHost().forEach(line -> line(out, "laptop", line));
        report.byService().forEach(line -> line(out, "service", line));
        // Written straight out, as the list exports are: figures and ids, nothing for the data mask to read.
        response.setContentType("text/csv");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment()
                        .filename("unit-economics-" + report.from() + "-" + report.to() + ".csv")
                        .build()
                        .toString());
        response.getWriter().write(out.toString());
    }

    private static LocalDate date(String name, @Nullable String value, LocalDate otherwise) {
        if (value == null || value.isBlank()) {
            return otherwise;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw ApiProblem.invalid(name, "is a date, as 2026-12-01.");
        }
    }

    private static void line(StringBuilder out, String by, EarningsLine line) {
        out.append(Csv.line(
                by,
                line.key(),
                line.sessions(),
                line.minutes(),
                line.chargedPaise(),
                line.freeCreditPaise(),
                line.renterPaidPaise(),
                line.refundedPaise(),
                line.hostsPaise(),
                line.oursPaise(),
                line.storagePaise(),
                line.emailPaise(),
                line.paymentFeesPaise(),
                line.gstOnFreePaise(),
                line.leftPaise(),
                line.leftPerSessionPaise(),
                line.leftPerGpuHourPaise()));
    }

    /** Sets what one of the things we count costs, from now on. */
    @RequiresPermission(AdminPermission.MONEY_ADJUST)
    @PostMapping("/prices")
    List<EarningsPrice> price(
            @AuthenticationPrincipal CurrentUser admin, @Valid @RequestBody EarningsPriceRequest request) {
        book.price(request.price(), request.value(), request.note(), audit.admin(admin));
        return CostBook.prices(jdbc).stream()
                .map(price ->
                        new EarningsPrice(price.price(), price.value(), price.note(), price.setBy(), price.setAt()))
                .toList();
    }

    /** Types a month's cost for one item; 0 takes it off. */
    @RequiresPermission(AdminPermission.MONEY_ADJUST)
    @PostMapping("/fixed-costs")
    List<EarningsFixedCost> fixedCost(
            @AuthenticationPrincipal CurrentUser admin, @Valid @RequestBody EarningsFixedCostRequest request) {
        var month = YearMonth.parse(request.month());
        book.fixed(month, request.item().strip(), request.amountPaise(), request.note(), audit.admin(admin));
        return CostBook.fixedIn(jdbc, month).stream()
                .map(cost ->
                        new EarningsFixedCost(cost.item(), cost.amountPaise(), cost.note(), cost.setBy(), cost.setAt()))
                .toList();
    }
}
