package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.AdminList;
import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.AdminReason;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.NoContactDetails;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.Approvals;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.InviteCredits;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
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
 * Invite codes, for the admin console (ADR 0024, ADR 0027): made by the same service as {@code create-invites},
 * shown once, and listed with who used each. A code itself is never stored, so the list never shows one. One may bring
 * free credit, and one nobody has used can be cancelled (ADR 0083).
 */
@RestController
@RequestMapping("/admin/v1/invites")
@ConditionalOnWebApplication
class AdminInvitesController {

    /** More codes than this at once is a bulk action, which another admin approves (ADR 0051). */
    static final int BULK = 20;

    private final InviteService invites;
    private final AuditTrail audit;
    private final JdbcClient jdbc;
    private final Approvals approvals;
    private final AdminPermissions permissions;
    private final Clock clock;

    AdminInvitesController(
            InviteService invites,
            AuditTrail audit,
            JdbcClient jdbc,
            Approvals approvals,
            AdminPermissions permissions,
            Clock clock) {
        this.permissions = permissions;
        this.clock = clock;
        this.approvals = approvals;
        this.invites = invites;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /**
     * {@code count} codes, from 1 to 200; {@code note} says who they're for and is the audit log's reason; each code
     * lapses {@code expiresInDays} days from now, or never when it isn't given; and unlocks renting, hosting or both
     * ({@code unlocks}, ADR 0058), both when it isn't given.
     */
    record AdminInviteRequest(
            @Min(1) @Max(InviteService.MAX_COUNT) int count,

            @NotBlank @Size(min = 2, max = 200) @NoContactDetails
            String note,

            @Min(1) @Max(365) @Nullable Integer expiresInDays,

            @Schema(allowableValues = {"renting", "hosting", "both"}) @Nullable
            String unlocks) {

        InviteService.Unlocks kind() {
            return AdminInvitesController.kind(unlocks);
        }
    }

    private static InviteService.Unlocks kind(@Nullable String unlocks) {
        if (unlocks == null) {
            return InviteService.Unlocks.BOTH;
        }
        if (!KINDS.contains(unlocks)) {
            throw ApiProblem.of(Problem.VALIDATION_FAILED, "A code unlocks renting, hosting or both.");
        }
        return InviteService.Unlocks.of(unlocks);
    }

    /**
     * One code, good for 30 days, that brings {@code creditPaise} of free credit (in paise) to whoever uses it. {@code note}
     * says who it's for; it unlocks both sides, or renting alone, since credit is for renting.
     */
    record AdminInviteWithCreditRequest(
            @NotBlank @Size(min = 2, max = 200) @NoContactDetails
            String note,

            @Positive long creditPaise,

            @Schema(allowableValues = {"renting", "both"}) @Nullable
            String unlocks) {}

    private static final Set<String> KINDS = Set.of("renting", "hosting", "both");

    /** The new codes, shown only now; each works once. */
    record AdminInvitesCreated(List<String> codes, @Nullable Instant expiresAt) {}

    /**
     * A code, without the code: its note, what it unlocks, who made it and when, when it lapses, and who used it. {@code
     * state} is where it stands now. {@code creditPaise} is the free credit it brings, null for none; once it's used,
     * {@code creditGivenAt} says when that was given, and null means it's still owed.
     */
    record AdminInvite(
            UUID id,
            @Nullable String note,

            @Schema(allowableValues = {"renting", "hosting", "both"})
            String unlocks,

            String createdBy,
            Instant createdAt,
            @Nullable Instant expiresAt,
            @Nullable UUID usedBy,
            @Nullable String usedByEmail,
            @Nullable String usedByUsername,
            @Nullable Instant usedAt,

            @Schema(allowableValues = {"waiting", "used", "expired", "cancelled"})
            String state,

            @Nullable Long creditPaise,
            @Nullable String creditCurrency,
            @Nullable Instant creditGivenAt,
            @Nullable Instant cancelledAt,
            long version) {}

    record AdminInvitePage(
            List<AdminInvite> invites, @Nullable String nextCursor) {}

    @RequiresPermission(value = AdminPermission.INVITES_CREATE, shownOnce = true)
    @PostMapping
    @ApiResponse(
            responseCode = "201",
            description =
                    "The codes, shown once; a repeat of the request is 409 secret-shown-once. More than 20 is 202 with"
                            + " the approval request.",
            content = @Content(schema = @Schema(implementation = AdminInvitesCreated.class)))
    ResponseEntity<?> create(
            @AuthenticationPrincipal CurrentUser admin, @Valid @RequestBody AdminInviteRequest request) {
        // Checked before a bulk request waits for its approval, too.
        var kind = request.kind();
        if (request.count() > BULK) {
            return approvals.submit(
                    admin,
                    IdentityGatedActions.INVITES_BULK,
                    null,
                    null,
                    request,
                    List.of(new Approvals.ApprovalChange("invite codes", 0, request.count())),
                    request.note().strip());
        }
        var expiry = Optional.ofNullable(request.expiresInDays()).map(Duration::ofDays);
        var created = invites.create(request.count(), request.note().strip(), expiry, kind, audit.admin(admin));
        return ResponseEntity.created(URI.create("/admin/v1/invites"))
                .body(new AdminInvitesCreated(created.codes(), created.expiresAt()));
    }

    /**
     * One code that brings free credit (ADR 0083). It counts against what the admin may give without another's approval from
     * now until it's cancelled or lapses, so it takes money's permission as well as an invite's; 409 {@code action-refused}
     * when it's more than they may give.
     */
    @RequiresPermission(value = AdminPermission.MONEY_ADJUST, shownOnce = true)
    @PostMapping("/with-credit")
    @ApiResponse(
            responseCode = "201",
            description = "The code, shown once; a repeat of the request is 409 secret-shown-once.",
            content = @Content(schema = @Schema(implementation = AdminInvitesCreated.class)))
    ResponseEntity<AdminInvitesCreated> createWithCredit(
            @AuthenticationPrincipal CurrentUser admin, @Valid @RequestBody AdminInviteWithCreditRequest request) {
        if (!permissions.has(admin.id(), AdminPermission.INVITES_CREATE)) {
            throw ApiProblem.of(
                    Problem.ADMIN_PERMISSION_REQUIRED,
                    "You need the " + AdminPermission.INVITES_CREATE.key()
                            + " permission for this too. An Owner can grant a role that has it.",
                    "permission",
                    AdminPermission.INVITES_CREATE.key());
        }
        var kind = kind(request.unlocks());
        if (kind == InviteService.Unlocks.HOSTING) {
            throw ApiProblem.of(
                    Problem.VALIDATION_FAILED, "Free credit is for renting, so this invite can't bring any.");
        }
        var created = refusing(() -> invites.createWithCredit(
                request.note().strip(), kind, Paise.of(request.creditPaise()), audit.admin(admin)));
        return ResponseEntity.created(URI.create("/admin/v1/invites"))
                .body(new AdminInvitesCreated(created.codes(), created.expiresAt()));
    }

    /** Cancels an invite nobody has used: its code stops working, and the credit it would bring is free to give again. */
    @RequiresPermission(value = AdminPermission.INVITES_CREATE, record = "invite")
    @PostMapping("/{id}/cancel")
    AdminInvite cancel(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        if (!refusing(() -> invites.cancel(id, request.reason(), audit.admin(admin)))) {
            throw noInvite();
        }
        return find(id);
    }

    /**
     * Gives the free credit a used invite still owes (ADR 0083); 409 {@code action-refused} when it owes none, or while it
     * can't be given, saying why.
     */
    @RequiresPermission(value = AdminPermission.MONEY_ADJUST, record = "invite")
    @PostMapping("/{id}/credit")
    AdminInvite giveCredit(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        if (!refusing(() -> invites.giveOwed(id, request.reason(), audit.admin(admin)))) {
            throw noInvite();
        }
        return find(id);
    }

    private static ApiProblem noInvite() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's no such invite.");
    }

    private static <T> T refusing(Supplier<T> action) {
        try {
            return action.get();
        } catch (InviteService.Refused | InviteCredits.Refused e) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, e.getMessage());
        }
    }

    private static final String COLUMNS =
            "i.id, i.note, i.unlocks, i.created_by, i.created_at, i.expires_at, i.used_by,"
                    + " u.email, u.username, i.used_at, i.credit_paise, i.credit_currency, i.credit_given_at, i.cancelled_at,"
                    + " i.version";
    private static final String FROM = "identity.invite_codes i left join identity.users u on u.id = i.used_by";

    private AdminInvite find(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from " + FROM + " where i.id = :id")
                .param("id", id)
                .query(this::invite)
                .single();
    }

    /** The list, its filters, orders and CSV (ADR 0052). */
    static final AdminListing LIST = AdminListing.of("invites", AdminPermission.INVITES_READ, false)
            .noBulk("An invite is made or cancelled on its own.")
            .select(COLUMNS)
            .from(FROM)
            .id("i.id")
            .sort("createdAt", AdminListing.Type.UUID, "i.id")
            .sortedBy("createdAt", true)
            .filter("used", "(i.used_at is not null) = cast(:used as boolean)")
            .filter("unlocks", "i.unlocks = :unlocks")
            .csv("id", "i.id")
            .csv("note", "i.note")
            .csv("unlocks", "i.unlocks")
            .csv("createdAt", "i.created_at")
            .csv("usedAt", "i.used_at")
            .csv("creditPaise", "i.credit_paise")
            .csv("creditCurrency", "i.credit_currency")
            .csv("creditGivenAt", "i.credit_given_at")
            .csv("cancelledAt", "i.cancelled_at")
            .build();

    /**
     * Every code, newest first; {@code used} true or false keeps only the used or the unused ones, and {@code unlocks}
     * only those of one kind.
     */
    @RequiresPermission(AdminPermission.INVITES_READ)
    @AdminList("invites")
    @GetMapping
    AdminInvitePage list(
            @RequestParam(required = false) @Nullable Boolean used,
            @RequestParam(required = false) @Schema(allowableValues = {"renting", "hosting", "both"}) @Nullable
                    String unlocks,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var page = LIST.page(
                jdbc, AdminListing.Asked.of(sort, "used", used, "unlocks", unlocks), cursor, limit, this::invite);
        return new AdminInvitePage(page.rows(), page.nextCursor());
    }

    private AdminInvite invite(ResultSet rs, int row) throws SQLException {
        var expiresAt = instant(rs, "expires_at");
        var usedAt = instant(rs, "used_at");
        var cancelledAt = instant(rs, "cancelled_at");
        return new AdminInvite(
                rs.getObject("id", UUID.class),
                rs.getString("note"),
                rs.getString("unlocks"),
                rs.getString("created_by"),
                rs.getTimestamp("created_at").toInstant(),
                expiresAt,
                rs.getObject("used_by", UUID.class),
                rs.getString("email"),
                rs.getString("username"),
                usedAt,
                state(usedAt, cancelledAt, expiresAt),
                rs.getObject("credit_paise", Long.class),
                rs.getString("credit_currency"),
                instant(rs, "credit_given_at"),
                cancelledAt,
                rs.getLong("version"));
    }

    private String state(@Nullable Instant usedAt, @Nullable Instant cancelledAt, @Nullable Instant expiresAt) {
        if (usedAt != null) {
            return "used";
        }
        if (cancelledAt != null) {
            return "cancelled";
        }
        return expiresAt != null && !expiresAt.isAfter(Instant.now(clock)) ? "expired" : "waiting";
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        var at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }
}
