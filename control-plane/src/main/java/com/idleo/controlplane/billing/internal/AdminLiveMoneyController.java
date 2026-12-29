package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.NoContactDetails;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.billing.LiveMoney;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The console's record of what's approved for real money (ADR 0099): recording one takes the permission that opens a
 * country and a second factor, and so does withdrawing one; both are audited. It locks only live keys: the test keys
 * move no money.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/admin/v1/live-money")
class AdminLiveMoneyController {

    private final LiveApprovals approvals;
    private final AuditTrail audit;

    AdminLiveMoneyController(LiveApprovals approvals, AuditTrail audit) {
        this.approvals = approvals;
        this.audit = audit;
    }

    /**
     * One approval.
     *
     * @param payments live payments from renters wait for it
     * @param payouts live payouts to hosts wait for it
     * @param document what it's in, such as a letter's title and reference; null while it isn't on record
     * @param givenBy who gave it
     * @param recordedBy the admin who recorded it
     */
    record LiveApproval(
            String approval,
            boolean payments,
            boolean payouts,
            boolean onRecord,
            @Nullable String document,
            @Nullable LocalDate documentDate,
            @Nullable String givenBy,
            @Nullable UUID recordedBy,
            @Nullable Instant recordedAt) {}

    /**
     * What real money waits for.
     *
     * @param paymentsReady every approval live payments need is on record
     * @param payoutsReady every approval live payouts need is on record
     */
    record LiveMoneyRecord(List<LiveApproval> approvals, boolean paymentsReady, boolean payoutsReady) {}

    record LiveApprovalRequest(
            @NotBlank @Size(min = 3, max = 200) @NoContactDetails
            String document,

            @NotNull LocalDate documentDate,

            @NotBlank @Size(min = 2, max = 100) @NoContactDetails
            String givenBy,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {}

    record LiveWithdrawRequest(
            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {}

    @RequiresPermission(AdminPermission.MARKETS_READ)
    @GetMapping
    LiveMoneyRecord get() {
        return view();
    }

    @RequiresPermission(AdminPermission.MARKETS_CHANGE)
    @PostMapping("/{approval}")
    LiveMoneyRecord record(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable String approval,
            @Valid @RequestBody LiveApprovalRequest request) {
        approvals.record(
                found(approval),
                request.document(),
                request.documentDate(),
                request.givenBy(),
                request.reason(),
                audit.admin(admin));
        return view();
    }

    @RequiresPermission(AdminPermission.MARKETS_CHANGE)
    @PostMapping("/{approval}/withdraw")
    LiveMoneyRecord withdraw(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable String approval,
            @Valid @RequestBody LiveWithdrawRequest request) {
        approvals.withdraw(found(approval), request.reason(), audit.admin(admin));
        return view();
    }

    private static LiveApprovals.Approval found(String key) {
        return LiveApprovals.Approval.of(key).orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "No such approval."));
    }

    private LiveMoneyRecord view() {
        var standing = approvals.standing();
        var all = Arrays.stream(LiveApprovals.Approval.values())
                .map(approval -> {
                    var recorded = standing.get(approval);
                    return new LiveApproval(
                            approval.key,
                            approval.needs.contains(LiveMoney.Way.PAYMENTS),
                            approval.needs.contains(LiveMoney.Way.PAYOUTS),
                            recorded != null,
                            recorded == null ? null : recorded.document(),
                            recorded == null ? null : recorded.documentDate(),
                            recorded == null ? null : recorded.givenBy(),
                            recorded == null ? null : recorded.recordedBy(),
                            recorded == null ? null : recorded.recordedAt());
                })
                .toList();
        return new LiveMoneyRecord(
                all,
                approvals.missing(LiveMoney.Way.PAYMENTS).isEmpty(),
                approvals.missing(LiveMoney.Way.PAYOUTS).isEmpty());
    }
}
