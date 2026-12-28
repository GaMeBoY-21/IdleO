package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.AdminList;
import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.AdminReason;
import com.idleo.controlplane.AdminTagged;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.NoContactDetails;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.Approvals;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ResponseEntity;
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
 * The review of software no renter may run on a host's GPU, for the admin console (ADR 0038): the queue (open first, oldest
 * first), one item with every signal on it, what the job did each minute and what the session cost, and the three things an
 * admin does: confirm it (the suspension stays, and the account may be banned), clear it (the account is reinstated and the
 * session's charge refunded) or add a note. Each is audited with the admin's typed reason.
 */
@RestController
@RequestMapping("/admin/v1/abuse")
@ConditionalOnWebApplication
class AdminAbuseController {

    /** The list, oldest first, its filters, orders and CSV (ADR 0052). */
    static final AdminListing LIST = AdminListing.of("abuse", AdminPermission.ABUSE_READ, false)
            .bulk("user", "i.renter_id", "i.renter_id", "'Review ' || right(cast(i.id as text), 8)", "tag", "warn")
            .select("""
                    i.*, coalesce((select array_agg(s.kind order by s.at, s.id) from trust.abuse_signals s
                                   where s.item_id = i.id), '{}') kinds""")
            .from("trust.abuse_items i")
            .id("i.id")
            .sort("createdAt", AdminListing.Type.UUID, "i.id")
            .sort("state", AdminListing.Type.TEXT, "i.state")
            .sortedBy("createdAt", false)
            .filter("state", "i.state = cast(:state as text)")
            .filter("renter", "i.renter_id = cast(:renter as uuid)")
            .filter("host", "i.host_id = cast(:host as uuid)")
            .filter("tagged", "i.renter_id in (:tagged)")
            .csv("id", "i.id")
            .csv("sessionId", "i.session_id")
            .csv("renterId", "i.renter_id")
            .csv("hostId", "i.host_id")
            .csv("state", "i.state")
            .csv("action", "i.action")
            .csv("createdAt", "i.created_at")
            .build();

    private final Approvals approvals;

    /**
     * An item, as the queue lists it.
     *
     * @param action what happened without an admin: {@code none}, {@code stopped} (the session) or {@code suspended} (the
     *     session, and its renter's account while the item was open)
     * @param kinds the kinds of signal on it, in the order they came
     * @param resolution the admin's reason when it was settled
     * @param aboutLaptop it makes us doubt the laptop, not its renter (ADR 0093): the renter can't be banned by it, and clearing
     *     it lets a laptop that a failed test job stopped have jobs and its earnings again
     */
    record AbuseSummary(
            UUID id,
            UUID sessionId,
            int attempt,
            UUID renterId,
            @Nullable UUID hostId,

            @Schema(allowableValues = {"open", "confirmed", "cleared"})
            String state,

            @Schema(allowableValues = {"none", "stopped", "suspended"})
            String action,

            boolean banned,
            List<String> kinds,
            Instant createdAt,
            @Nullable Instant resolvedAt,
            @Nullable String resolution,
            boolean aboutLaptop,
            long version) {}

    record AbusePage(List<AbuseSummary> items, @Nullable String nextCursor) {}

    /** One signal: what the runner or the behaviour reports showed, and whether the runner stopped the session for it. */
    record AbuseSignalView(
            @Schema(
                    allowableValues = {
                        "process_name",
                        "process_hash",
                        "pool_lookup",
                        "connection_drops",
                        "mining_pattern",
                        "linked_accounts",
                        "rents_one_host",
                        "test_wrong",
                        "test_slow",
                        "no_trace",
                        "gpu_idle"
                    })
            String kind,

            String detail,
            String sha256,
            long count,
            boolean stopped,
            Instant at) {}

    record AbuseNoteView(UUID authorId, String note, Instant at) {}

    /** What the job did in one minute. */
    record BehaviourMinute(
            int minuteIndex,
            int gpuPercent,
            int memoryPercent,
            int pcieKbPerSecond,
            long networkOutBytes,
            long networkInBytes,
            long printedLines,
            long connectionsDropped) {}

    /**
     * An item with its evidence. {@code paidPaise} is what the renter paid for the session, net of what was given back, and
     * so what clearing refunds; {@code refundedPaise} is what clearing did refund.
     */
    record AbuseDetail(
            AbuseSummary item,
            List<AbuseSignalView> signals,
            List<AbuseNoteView> notes,
            List<BehaviourMinute> behaviour,
            long paidPaise,
            @Nullable Long refundedPaise,
            String currency) {}

    /** Confirming: {@code ban} is true to ban the account, which only clearing the item lifts. */
    record AbuseConfirm(
            boolean ban,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {

        AbuseConfirm {
            reason = reason == null ? null : reason.strip();
        }
    }

    /** A note, which is its own reason. */
    record AbuseNote(
            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String note) {

        AbuseNote {
            note = note == null ? null : note.strip();
        }
    }

    /**
     * Adding a program's build to the blocklist from a confirmed item: {@code sha256} is one this item's flagged program
     * showed, {@code kind} what it is for.
     */
    record BlocklistAdd(
            @NotBlank @Size(min = 64, max = 64) @Schema(description = "64 lower-case hex digits")
            String sha256,

            @NotBlank @Schema(allowableValues = {"miner", "password_cracker"})
            String kind,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {

        BlocklistAdd {
            reason = reason == null ? null : reason.strip();
        }
    }

    /** A build waiting to go on the signed blocklist, and whether the published list names it yet. */
    record BlocklistAddition(
            UUID id,
            UUID itemId,
            String sha256,
            String name,

            @Schema(allowableValues = {"miner", "password_cracker"})
            String kind,

            String reason,
            UUID addedBy,
            Instant createdAt,
            boolean published,
            long version) {}

    record BlocklistAdditionList(
            List<BlocklistAddition> additions, @Nullable String nextCursor) {}

    private final AbuseReviews reviews;
    private final AuditTrail audit;
    private final JdbcClient jdbc;
    private final AdminTagged tagged;
    private final LearnedBuilds blocklist;

    AdminAbuseController(
            AbuseReviews reviews,
            AuditTrail audit,
            JdbcClient jdbc,
            LearnedBuilds blocklist,
            Approvals approvals,
            AdminTagged tagged) {
        this.tagged = tagged;
        this.approvals = approvals;
        this.reviews = reviews;
        this.audit = audit;
        this.jdbc = jdbc;
        this.blocklist = blocklist;
    }

    /** {@code state} is {@code open} (the default), {@code confirmed}, {@code cleared} or {@code all}; oldest first. */
    @RequiresPermission(AdminPermission.ABUSE_READ)
    @AdminList("abuse")
    @GetMapping
    AbusePage list(
            @RequestParam(required = false) @Nullable String state,
            @RequestParam(required = false) @Nullable UUID renter,
            @RequestParam(required = false) @Nullable UUID host,
            @RequestParam(required = false) @Nullable String tag,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var which = state == null || state.isBlank() ? "open" : state.strip();
        if (!List.of("open", "confirmed", "cleared", "all").contains(which)) {
            throw ApiProblem.invalid("state", "must be open, confirmed, cleared or all.");
        }
        var page = LIST.page(
                jdbc,
                AdminListing.Asked.of(
                        sort,
                        "state",
                        which.equals("all") ? null : which,
                        "renter",
                        renter,
                        "host",
                        host,
                        "tagged",
                        tagged.subjects("user", tag)),
                cursor,
                limit,
                AdminAbuseController::summary);
        return new AbusePage(page.rows(), page.nextCursor());
    }

    @RequiresPermission(AdminPermission.ABUSE_READ)
    @GetMapping("/{id}")
    AbuseDetail get(@PathVariable UUID id) {
        var item = reviews.find(id).orElseThrow(AdminAbuseController::notFound);
        var summary = jdbc.sql("""
                        select i.*, coalesce((select array_agg(s.kind order by s.at, s.id) from trust.abuse_signals s
                                              where s.item_id = i.id), '{}') kinds
                        from trust.abuse_items i where i.id = :id
                        """)
                .param("id", id)
                .query(AdminAbuseController::summary)
                .single();
        var behaviour = jdbc.sql("""
                        select * from (
                            select * from trust.behavior_samples where session_id = :session
                            order by attempt desc, minute_index desc limit 60) recent
                        order by attempt, minute_index
                        """)
                .param("session", item.sessionId())
                .query((rs, n) -> new BehaviourMinute(
                        rs.getInt("minute_index"),
                        rs.getInt("util_pct"),
                        rs.getInt("memory_pct"),
                        rs.getInt("pcie_kb_s"),
                        rs.getLong("net_out"),
                        rs.getLong("net_in"),
                        rs.getLong("printed"),
                        rs.getLong("conn_drops")))
                .list();
        var paid = reviews.paid(item.sessionId());
        return new AbuseDetail(
                summary,
                reviews.signals(id).stream()
                        .map(signal -> new AbuseSignalView(
                                signal.kind(),
                                signal.detail(),
                                signal.sha256(),
                                signal.count(),
                                signal.stopped(),
                                signal.at()))
                        .toList(),
                reviews.notes(id).stream()
                        .map(note -> new AbuseNoteView(note.authorId(), note.note(), note.at()))
                        .toList(),
                behaviour,
                paid.minorUnits(),
                item.refundPaise(),
                paid.currencyCode());
    }

    /**
     * Confirms an open item: the suspension stays, and the account is banned if asked (a ban is lifted only by clearing the
     * item). 409 {@code action-refused} for an item already cleared, or an account that can't be banned.
     */
    @RequiresPermission(value = AdminPermission.ABUSE_DECIDE, record = "abuse_item")
    @PostMapping("/{id}/confirm")
    AbuseDetail confirm(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AbuseConfirm request) {
        settled(reviews.confirm(id, request.ban(), request.reason(), audit.admin(admin)));
        return get(id);
    }

    /**
     * Asks to clear an item: the account is reinstated and everything the session cost its renter is refunded, one ledger
     * transaction. It lifts a suspension or a ban, so another admin approves it (ADR 0051).
     */
    @RequiresPermission(value = AdminPermission.ABUSE_CLEAR, record = "abuse_item")
    @PostMapping("/{id}/clear")
    ResponseEntity<Approvals.AdminApproval> clear(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        var item = get(id).item();
        return approvals.submit(
                admin,
                TrustGatedActions.ABUSE_CLEAR,
                "abuse_item",
                id.toString(),
                Map.of("id", id),
                List.of(new Approvals.ApprovalChange("review of user " + item.renterId(), item.state(), "cleared")),
                request.reason());
    }

    /** Clears it, once another admin has approved. */
    void clearNow(UUID id, String reason, AuditTrail.Actor actor) {
        settled(reviews.clear(id, reason, actor));
    }

    /**
     * Adds the build of a program this confirmed item flagged to the blocklist, with the admin's reason, audited. The
     * signed file is made offline with the release key ({@code scripts/release/blocklist.sh}); until it is published the
     * build shows as waiting. 409 {@code action-refused} unless the item is confirmed and this build is one it saw.
     */
    @RequiresPermission(value = AdminPermission.ABUSE_BLOCKLIST, record = "abuse_item")
    @PostMapping("/{id}/blocklist")
    BlocklistAdditionList addToBlocklist(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody BlocklistAdd request) {
        if (!request.sha256().matches("[0-9a-f]{64}")) {
            throw ApiProblem.invalid("sha256", "must be 64 lower-case hex digits.");
        }
        if (!List.of("miner", "password_cracker").contains(request.kind())) {
            throw ApiProblem.invalid("kind", "must be miner or password_cracker.");
        }
        switch (blocklist.add(id, request.sha256(), request.kind(), request.reason(), audit.admin(admin), admin.id())) {
            case LearnedBuilds.Result.Done _ -> {
                // Listed with the rest.
            }
            case LearnedBuilds.Result.NotFound _ -> throw notFound();
            case LearnedBuilds.Result.Refused refused -> throw ApiProblem.of(Problem.ACTION_REFUSED, refused.why());
        }
        return additions(null, null, null);
    }

    /** Every build waiting to go on the blocklist, newest first, and whether the published list names it. */
    @RequiresPermission(AdminPermission.ABUSE_READ)
    @AdminList("blocklist-additions")
    @GetMapping("/blocklist-additions")
    BlocklistAdditionList additions(
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var page = blocklist.page(sort, cursor, limit);
        return new BlocklistAdditionList(
                page.rows().stream()
                        .map(addition -> new BlocklistAddition(
                                addition.id(),
                                addition.itemId(),
                                addition.sha256(),
                                addition.name(),
                                addition.kind(),
                                addition.reason(),
                                addition.addedBy(),
                                addition.createdAt(),
                                addition.published(),
                                addition.version()))
                        .toList(),
                page.nextCursor());
    }

    /** Takes a build back off: the next signed file leaves it out. Audited with the admin's reason. */
    @RequiresPermission(value = AdminPermission.ABUSE_BLOCKLIST, record = "blocklist_addition")
    @PostMapping("/blocklist-additions/{additionId}/remove")
    BlocklistAdditionList removeFromBlocklist(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID additionId,
            @Valid @RequestBody AdminReason request) {
        switch (blocklist.remove(additionId, request.reason(), audit.admin(admin))) {
            case LearnedBuilds.Result.Done _ -> {
                // Gone from the list.
            }
            case LearnedBuilds.Result.NotFound _ -> throw ApiProblem.of(Problem.NOT_FOUND, "There's no such entry.");
            case LearnedBuilds.Result.Refused refused -> throw ApiProblem.of(Problem.ACTION_REFUSED, refused.why());
        }
        return additions(null, null, null);
    }

    /** Adds a note to the item. */
    @RequiresPermission(value = AdminPermission.ABUSE_DECIDE, record = "abuse_item")
    @PostMapping("/{id}/notes")
    AbuseDetail note(
            @AuthenticationPrincipal CurrentUser admin, @PathVariable UUID id, @Valid @RequestBody AbuseNote request) {
        settled(reviews.note(id, request.note(), audit.admin(admin)));
        return get(id);
    }

    private static void settled(AbuseReviews.Result result) {
        switch (result) {
            case AbuseReviews.Result.Done _ -> {
                // Shown as it is now.
            }
            case AbuseReviews.Result.NotFound _ -> throw notFound();
            case AbuseReviews.Result.Refused refused -> throw ApiProblem.of(Problem.ACTION_REFUSED, refused.why());
        }
    }

    private static ApiProblem notFound() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's no such review.");
    }

    private static AbuseSummary summary(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        var item = AbuseReviews.item(rs, row);
        var kinds = List.of((String[]) rs.getArray("kinds").getArray());
        return new AbuseSummary(
                item.id(),
                item.sessionId(),
                item.attempt(),
                item.renterId(),
                item.hostId(),
                item.state(),
                item.action(),
                item.banned(),
                kinds,
                item.createdAt(),
                item.resolvedAt(),
                item.resolution(),
                item.aboutLaptop(),
                item.version());
    }
}
