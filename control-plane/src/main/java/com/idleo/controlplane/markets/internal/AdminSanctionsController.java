package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.AdminList;
import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.AdminReason;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.markets.internal.SanctionsFiles.ListName;
import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * People whose name is on a sanctions list (ADR 0066), for an admin to decide: cleared, it's someone else with the name, and
 * their payouts go on; confirmed, it's them, and their payouts stay held while the Owner takes advice. Neither suspends
 * anyone: that's the enforcement ladder's, and a person's to choose.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/admin/v1/sanctions-matches")
class AdminSanctionsController {

    static final AdminListing LIST = AdminListing.of("sanctions-matches", AdminPermission.SANCTIONS_READ, true)
            .noBulk("Each match is someone's money, and is decided on its own.")
            .select(
                    "id, user_id, list, entry_ref, listed_name, state, found_at, decided_at, decided_by, reason, version")
            .from("markets.sanctions_matches")
            .id("id")
            .sort("foundAt", AdminListing.Type.UUID, "id")
            .sortedBy("foundAt", true)
            .filter("state", "state = :state")
            .filter("user", "user_id = cast(:user as uuid)")
            .csv("id", "id")
            .csv("userId", "user_id")
            .csv("list", "list")
            .csv("entryRef", "entry_ref")
            .csv("state", "state")
            .csv("foundAt", "found_at")
            .csv("decidedAt", "decided_at")
            .csv("decidedBy", "decided_by")
            .build();

    private final JdbcClient jdbc;
    private final AuditTrail audit;
    private final Clock clock;

    AdminSanctionsController(JdbcClient jdbc, AuditTrail audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * One match.
     *
     * @param list whose list it is, in words, and {@code entryRef} the entry's own reference there
     * @param listedName the name as the list has it: public, the publisher's own
     * @param state {@code open}, {@code cleared} (someone else) or {@code confirmed} (them)
     */
    record AdminSanctionsMatch(
            UUID id,
            UUID userId,
            String list,
            String entryRef,
            String listedName,
            String state,
            Instant foundAt,
            @Nullable Instant decidedAt,
            @Nullable String decidedBy,
            @Nullable String reason,
            long version) {}

    record AdminSanctionsMatchPage(
            List<AdminSanctionsMatch> matches, @Nullable String nextCursor) {}

    @RequiresPermission(AdminPermission.SANCTIONS_READ)
    @AdminList("sanctions-matches")
    @GetMapping
    AdminSanctionsMatchPage list(
            @RequestParam(required = false) @Nullable String state,
            @RequestParam(required = false) @Nullable UUID user,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var page = LIST.page(
                jdbc,
                AdminListing.Asked.of(sort, "state", state, "user", user),
                cursor,
                limit,
                AdminSanctionsController::match);
        return new AdminSanctionsMatchPage(page.rows(), page.nextCursor());
    }

    /** It's someone else with the name: their payouts go on, and this entry isn't raised for them again. */
    @RequiresPermission(value = AdminPermission.SANCTIONS_DECIDE, record = "sanctions_match")
    @PostMapping("/{id}/clear")
    @Transactional
    public AdminSanctionsMatch clear(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        return decide(admin, id, "cleared", request.reason());
    }

    /** It's them: their payouts stay held. */
    @RequiresPermission(value = AdminPermission.SANCTIONS_DECIDE, record = "sanctions_match")
    @PostMapping("/{id}/confirm")
    @Transactional
    public AdminSanctionsMatch confirm(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        return decide(admin, id, "confirmed", request.reason());
    }

    private AdminSanctionsMatch decide(CurrentUser admin, UUID id, String state, String reason) {
        var before = jdbc.sql("select * from markets.sanctions_matches where id = :id for update")
                .param("id", id)
                .query(AdminSanctionsController::match)
                .optional()
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no match " + id + "."));
        if (before.state().equals(state)) {
            return before;
        }
        var actor = audit.admin(admin);
        jdbc.sql("""
                        update markets.sanctions_matches
                        set state = :state, decided_at = :now, decided_by = :by, reason = :reason where id = :id
                        """)
                .param("state", state)
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("by", actor.label())
                .param("reason", reason)
                .param("id", id)
                .update();
        audit.record(new AuditTrail.Entry(
                actor,
                state.equals("cleared") ? "sanctions.clear" : "sanctions.confirm",
                "user",
                before.userId().toString(),
                reason,
                Map.of("state", before.state()),
                Map.of("state", state, "matchId", id.toString(), "entryRef", before.entryRef())));
        return jdbc.sql("select * from markets.sanctions_matches where id = :id")
                .param("id", id)
                .query(AdminSanctionsController::match)
                .single();
    }

    private static AdminSanctionsMatch match(ResultSet rs, int row) throws SQLException {
        var decided = rs.getTimestamp("decided_at");
        return new AdminSanctionsMatch(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                ListName.titleOf(rs.getString("list")),
                rs.getString("entry_ref"),
                rs.getString("listed_name"),
                rs.getString("state"),
                rs.getTimestamp("found_at").toInstant(),
                decided == null ? null : decided.toInstant(),
                rs.getString("decided_by"),
                rs.getString("reason"),
                rs.getLong("version"));
    }
}
