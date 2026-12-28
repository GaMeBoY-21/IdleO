package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AdminList;
import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.AdminReason;
import com.idleo.controlplane.AdminTagged;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.NoContactDetails;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Money in, for the admin console (ADR 0039): top-ups found by the renter, the top-up, or Razorpay's order or payment
 * id; the payment reconciliation's runs and items, a day run again by hand and an item accepted with a reason; and
 * chargebacks with what we hold as evidence and the date it's due in Razorpay's dashboard.
 */
@RestController
@RequestMapping("/admin/v1")
@ConditionalOnWebApplication
class AdminPaymentsController {

    /** The list of payments, its filters, orders and CSV (ADR 0052). */
    static final AdminListing PAYMENTS = AdminListing.of("payments", AdminPermission.PAYMENTS_READ, true)
            .bulk("payment", "id", "user_id", "'Payment ' || right(cast(id as text), 8)", "tag")
            .from("billing.topups")
            .sort("createdAt", AdminListing.Type.UUID, "id")
            .sort("amount", AdminListing.Type.NUMBER, "amount_paise")
            .sort("status", AdminListing.Type.TEXT, "status")
            .sortedBy("createdAt", true)
            .filter("id", "user_id = cast(:id as uuid) or id = cast(:id as uuid)")
            .filter("razorpay", "order_id = cast(:razorpay as text) or payment_id = cast(:razorpay as text)")
            .filter("status", "status = cast(:status as text)")
            .filter("tagged", "id in (:tagged)")
            .csv("id", "id")
            .csv("userId", "user_id")
            .csv("amountPaise", "amount_paise")
            .csv("currency", "currency")
            .csv("status", "status")
            .csv("orderId", "order_id")
            .csv("paymentId", "payment_id")
            .csv("method", "method")
            .csv("createdAt", "created_at")
            .csv("paidAt", "paid_at")
            .build();

    /** The list of chargebacks, its filters, orders and CSV (ADR 0052). */
    static final AdminListing CHARGEBACKS = AdminListing.of("chargebacks", AdminPermission.PAYMENTS_READ, true)
            .bulk("user", "user_id", "user_id", "'Chargeback ' || right(cast(id as text), 8)", "tag")
            .from("billing.chargebacks")
            .sort("receivedAt", AdminListing.Type.TIME, "received_at")
            .sort("amount", AdminListing.Type.NUMBER, "amount_paise")
            .sortedBy("receivedAt", true)
            .filter("open", "outcome is null and cast(:open as boolean)")
            .filter("tagged", "user_id in (:tagged)")
            .csv("id", "id")
            .csv("disputeId", "dispute_id")
            .csv("paymentId", "payment_id")
            .csv("userId", "user_id")
            .csv("amountPaise", "amount_paise")
            .csv("currency", "currency")
            .csv("status", "status")
            .csv("outcome", "outcome")
            .csv("receivedAt", "received_at")
            .build();

    private final TopUps topUps;
    private final Invoices invoices;
    private final PaymentReconciliation reconciliation;
    private final Chargebacks chargebacks;
    private final JdbcClient jdbc;
    private final AdminTagged tagged;
    private final AuditTrail audit;

    AdminPaymentsController(
            TopUps topUps,
            Invoices invoices,
            PaymentReconciliation reconciliation,
            Chargebacks chargebacks,
            AuditTrail audit,
            JdbcClient jdbc,
            AdminTagged tagged) {
        this.jdbc = jdbc;
        this.tagged = tagged;
        this.topUps = topUps;
        this.invoices = invoices;
        this.reconciliation = reconciliation;
        this.chargebacks = chargebacks;
        this.audit = audit;
    }

    record AdminPayment(
            UUID id,
            UUID userId,
            long amountPaise,
            String currency,
            String status,
            String orderId,
            @Nullable String paymentId,
            @Nullable String method,
            @Nullable String cardNetwork,
            @Nullable String cardLast4,
            @Nullable String failureReason,
            @Nullable String creditedBy,
            @Nullable UUID invoiceId,
            @Nullable String invoiceNumber,
            Instant createdAt,
            @Nullable Instant paidAt) {}

    record AdminPaymentList(
            List<AdminPayment> payments, @Nullable String nextCursor) {}

    record AdminPaymentMismatch(
            UUID id,
            String kind,
            String subject,
            @Nullable String paymentId,
            @Nullable UUID topUpId,
            @Nullable UUID userId,
            @Nullable Long ourPaise,
            @Nullable Long theirPaise,
            String currency,
            @Nullable String ourStatus,
            @Nullable String theirStatus,
            String detail,
            String state,
            Instant foundAt,
            Instant lastFoundAt,
            @Nullable Instant closedAt,
            @Nullable String closedBy,
            @Nullable String closeReason,
            long version) {}

    record AdminPaymentReconciliationRun(
            UUID id,
            LocalDate day,
            String trigger,
            Instant startedAt,
            @Nullable Instant finishedAt,
            @Nullable Integer payments,
            @Nullable Integer refunds,
            @Nullable Integer found,
            @Nullable Integer open,
            @Nullable String failure) {}

    record AdminPaymentReconciliation(
            List<AdminPaymentReconciliationRun> runs,
            List<AdminPaymentMismatch> mismatches,
            @Nullable String nextCursor) {}

    /** Runs {@code day} (India's; today when left out) again now. */
    record RunPaymentReconciliation(
            @Nullable LocalDate day,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {}

    record AdminChargebackSession(UUID sessionId, long paidFromThisPaymentPaise) {}

    record AdminChargeback(
            UUID id,
            String disputeId,
            String paymentId,
            @Nullable UUID userId,
            long amountPaise,
            String currency,
            @Nullable String reasonCode,
            @Nullable String phase,
            String status,
            @Nullable Instant respondBy,
            long deductedPaise,
            long frozenPaise,
            @Nullable Long lostPaise,
            @Nullable Long releasedPaise,
            @Nullable String outcome,
            Instant openedAt,
            @Nullable Instant settledAt,
            @Nullable AdminPayment payment,
            List<AdminChargebackSession> sessions) {}

    record AdminChargebackList(
            List<AdminChargeback> chargebacks, @Nullable String nextCursor) {}

    /** {@code query}: a renter's id, a top-up's id, or Razorpay's order or payment id. */
    @RequiresPermission(AdminPermission.PAYMENTS_READ)
    @AdminList("payments")
    @GetMapping("/payments")
    AdminPaymentList payments(
            @RequestParam(required = false) @Nullable String query,
            @RequestParam(required = false) @Nullable String status,
            @RequestParam(required = false) @Nullable String tag,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var text = query == null ? "" : query.strip();
        var page = PAYMENTS.page(
                jdbc,
                AdminListing.Asked.of(
                        sort,
                        "id",
                        uuidOrNull(text),
                        "razorpay",
                        uuidOrNull(text) == null ? text : null,
                        "status",
                        status,
                        "tagged",
                        tagged.subjects("payment", tag)),
                cursor,
                limit,
                TopUps::topUp);
        // The page's documents at once: looked up row by row, they were 50 of the request's 58 statements.
        var documents =
                invoices.ofTopUps(page.rows().stream().map(TopUps.TopUp::id).toList());
        return new AdminPaymentList(
                page.rows().stream()
                        .map(topUp -> payment(topUp, Optional.ofNullable(documents.get(topUp.id()))))
                        .toList(),
                page.nextCursor());
    }

    private static @Nullable UUID uuidOrNull(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException notOne) {
            return null;
        }
    }

    /** {@code state}: open (the default), fixed, accepted or all. */
    @RequiresPermission(AdminPermission.PAYMENTS_READ)
    @AdminList("payment-mismatches")
    @GetMapping("/payments/reconciliation")
    AdminPaymentReconciliation reconciliation(
            @RequestParam(defaultValue = "open") String state,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var page = reconciliation.mismatches(state, sort, cursor, limit);
        return new AdminPaymentReconciliation(
                reconciliation.runs(14).stream()
                        .map(AdminPaymentsController::run)
                        .toList(),
                page.rows().stream().map(AdminPaymentsController::mismatch).toList(),
                page.nextCursor());
    }

    @RequiresPermission(AdminPermission.RECONCILIATION_RUN)
    @PostMapping("/payments/reconciliation")
    AdminPaymentReconciliationRun runReconciliation(
            @AuthenticationPrincipal CurrentUser admin, @Valid @RequestBody RunPaymentReconciliation request) {
        return run(refusing(() -> reconciliation.run(request.day(), audit.admin(admin), request.reason())));
    }

    @RequiresPermission(value = AdminPermission.RECONCILIATION_ACCEPT, record = "payment_mismatch")
    @PostMapping("/payments/mismatches/{id}/accept")
    AdminPaymentMismatch accept(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        reconciliation
                .mismatch(id)
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no mismatch " + id + "."));
        return mismatch(refusing(() -> reconciliation.accept(id, request.reason(), audit.admin(admin))));
    }

    /** The open ones by the date evidence is due (the default), or {@code all}, the newest first. */
    @RequiresPermission(AdminPermission.PAYMENTS_READ)
    @AdminList("chargebacks")
    @GetMapping("/chargebacks")
    AdminChargebackList chargebacks(
            @RequestParam(defaultValue = "open") String state,
            @RequestParam(required = false) @Nullable String tag,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var page = CHARGEBACKS.page(
                jdbc,
                AdminListing.Asked.of(
                        sort,
                        "open",
                        state.equals("all") ? null : Boolean.TRUE,
                        "tagged",
                        tagged.subjects("user", tag)),
                cursor,
                limit,
                Chargebacks::chargeback);
        return new AdminChargebackList(
                page.rows().stream().map(this::chargeback).toList(), page.nextCursor());
    }

    @RequiresPermission(AdminPermission.PAYMENTS_READ)
    @GetMapping("/chargebacks/{id}")
    AdminChargeback chargeback(@PathVariable UUID id) {
        return chargeback(chargebacks
                .find(id)
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no chargeback " + id + ".")));
    }

    private AdminChargeback chargeback(Chargebacks.Chargeback chargeback) {
        var payment = chargeback.topUpId() == null
                ? null
                : topUps.find(chargeback.topUpId()).map(this::payment).orElse(null);
        return new AdminChargeback(
                chargeback.id(),
                chargeback.disputeId(),
                chargeback.paymentId(),
                chargeback.userId(),
                chargeback.amount().minorUnits(),
                chargeback.currency(),
                chargeback.reasonCode(),
                chargeback.phase(),
                chargeback.status(),
                chargeback.respondBy(),
                chargeback.deducted().minorUnits(),
                chargeback.frozen().minorUnits(),
                chargeback.lost() == null ? null : chargeback.lost().minorUnits(),
                chargeback.released() == null ? null : chargeback.released().minorUnits(),
                chargeback.outcome(),
                chargeback.openedAt(),
                chargeback.settledAt(),
                payment,
                chargebacks.spentFrom(chargeback).stream()
                        .map(spent -> new AdminChargebackSession(
                                spent.sessionId(), spent.amount().minorUnits()))
                        .toList());
    }

    private AdminPayment payment(TopUps.TopUp topUp) {
        return payment(topUp, invoices.ofTopUp(topUp.id()));
    }

    private static AdminPayment payment(TopUps.TopUp topUp, Optional<Invoices.Invoice> invoice) {
        return new AdminPayment(
                topUp.id(),
                topUp.userId(),
                topUp.amount().minorUnits(),
                topUp.amount().currencyCode(),
                topUp.status().dbValue(),
                topUp.orderId(),
                topUp.paymentId(),
                topUp.method(),
                topUp.cardNetwork(),
                topUp.cardLast4(),
                topUp.failureReason(),
                topUp.creditedBy(),
                invoice.map(Invoices.Invoice::id).orElse(null),
                invoice.map(Invoices.Invoice::number).orElse(null),
                topUp.createdAt(),
                topUp.paidAt());
    }

    private static AdminPaymentReconciliationRun run(PaymentReconciliation.Run run) {
        return new AdminPaymentReconciliationRun(
                run.id(),
                run.day(),
                run.trigger(),
                run.startedAt(),
                run.finishedAt(),
                run.payments(),
                run.refunds(),
                run.found(),
                run.open(),
                run.failure());
    }

    private static AdminPaymentMismatch mismatch(PaymentReconciliation.Mismatch item) {
        return new AdminPaymentMismatch(
                item.id(),
                item.kind(),
                item.subject(),
                item.paymentId(),
                item.topUpId(),
                item.userId(),
                item.ourPaise(),
                item.theirPaise(),
                item.currency(),
                item.ourStatus(),
                item.theirStatus(),
                item.detail(),
                item.state(),
                item.foundAt(),
                item.lastFoundAt(),
                item.closedAt(),
                item.closedBy(),
                item.closeReason(),
                item.version());
    }

    private static <T> T refusing(Supplier<T> action) {
        try {
            return action.get();
        } catch (IllegalArgumentException refused) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, refused.getMessage());
        }
    }
}
