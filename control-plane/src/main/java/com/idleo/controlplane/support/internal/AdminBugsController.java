package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.AdminList;
import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.AdminAccess;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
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
 * Bug reports, for the admin console (ADR 0106): the list, one report with what its browser said and the likely
 * duplicates, and an admin's decision on it. A report is the ticket's: its conversation is the ticket's page.
 */
@RestController
@RequestMapping("/admin/v1/bugs")
@ConditionalOnWebApplication
class AdminBugsController {

    private static final String REPORTED =
            "1 + (select count(*) from support.bugs d where d.duplicate_of = b.ticket_id)";
    private static final String RANK =
            "case b.severity when 'critical' then 4 when 'major' then 3 when 'minor' then 2 else 1 end";
    private static final Pattern NUMBER = Pattern.compile("#?([0-9]{1,18})");

    /** Every bug report, the most severe first, and its CSV (ADR 0052). Its title is what the person wrote. */
    static final AdminListing LIST = AdminListing.of("bugs", AdminPermission.BUGS_READ, true)
            .noBulk("A bug report is decided one at a time.")
            .select("b.ticket_id, t.number, t.topic, b.title, b.severity, b.state, b.area, b.assignee, "
                    + "b.duplicate_of, b.created_at, b.updated_at, b.version, " + REPORTED + " as reported")
            .from("support.bugs b join support.tickets t on t.id = b.ticket_id")
            .id("b.ticket_id")
            .sort("severity", AdminListing.Type.NUMBER, RANK)
            .sort("createdAt", AdminListing.Type.TIME, "b.created_at")
            .sort("number", AdminListing.Type.NUMBER, "t.number")
            .sort("reported", AdminListing.Type.NUMBER, REPORTED)
            .sortedBy("severity", true)
            .filter("severity", "b.severity = cast(:severity as text)")
            .filter("state", "b.state = cast(:state as text)")
            .filter("area", "b.area ilike '%' || cast(:area as text) || '%'")
            .filter("assignee", "b.assignee = cast(:assignee as uuid)")
            .filter("number", "t.number = cast(:number as bigint)")
            .filter("words", "to_tsvector('simple', b.title) @@ plainto_tsquery('simple', cast(:words as text))")
            .filter("reported", REPORTED + " >= cast(:reported as bigint)")
            .filter("before", "b.created_at < cast(:before as timestamptz)")
            .csv("id", "b.ticket_id")
            .csv("number", "t.number")
            .csv("title", "b.title")
            .csv("severity", "b.severity")
            .csv("state", "b.state")
            .csv("area", "b.area")
            .csv("reported", REPORTED)
            .csv("assignee", "b.assignee")
            .csv("createdAt", "b.created_at")
            .build();

    private final Bugs bugs;
    private final Tickets tickets;
    private final Attachments attachments;
    private final AdminAccess access;
    private final AuditTrail audit;
    private final JdbcClient jdbc;
    private final Clock clock;

    AdminBugsController(
            Bugs bugs,
            Tickets tickets,
            Attachments attachments,
            AdminAccess access,
            AuditTrail audit,
            JdbcClient jdbc,
            Clock clock) {
        this.bugs = bugs;
        this.tickets = tickets;
        this.attachments = attachments;
        this.access = access;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** One row: {@code reported} counts the report and its duplicates. */
    record AdminBugRow(
            UUID id,
            long number,
            String title,
            String severity,
            String state,
            @Nullable String area,
            long reported,
            @Nullable UUID assignee,
            @Nullable UUID duplicateOf,
            Instant createdAt,
            Instant updatedAt) {}

    record AdminBugPage(List<AdminBugRow> bugs, @Nullable String nextCursor) {}

    record AdminBugContext(
            @Nullable String page,
            @Nullable String site,
            @Nullable String appVersion,
            @Nullable String browser,
            @Nullable String system,
            @Nullable String windowSize,
            @Nullable String language,
            @Nullable String errorType,
            @Nullable String traceId) {}

    record AdminBugLikely(UUID id, long number, String title, String state, boolean sameError, boolean samePage) {}

    record AdminBugDuplicate(UUID id, long number, String title) {}

    record AdminBugAssignee(UUID id, String name) {}

    record AdminBugFile(UUID id, String kind, String name, long sizeBytes) {}

    record AdminBug(
            UUID id,
            long number,
            @Nullable UUID userId,
            String title,
            String description,

            @Schema(allowableValues = {"blocked", "workaround", "small"}) @Nullable
            String stops,

            @Nullable String expected,
            @Nullable String steps,
            AdminBugContext context,

            @Schema(allowableValues = {"critical", "major", "minor", "trivial"})
            String severity,

            @Schema(
                    allowableValues = {
                        "new",
                        "confirmed",
                        "in_progress",
                        "fixed",
                        "duplicate",
                        "cannot_reproduce",
                        "not_a_bug",
                        "wont_fix"
                    })
            String state,

            @Nullable String reason,
            @Nullable String fixedIn,
            @Nullable String area,
            @Nullable UUID assignee,
            @Nullable AdminBugDuplicate main,
            @Nullable String link,
            Instant createdAt,
            Instant updatedAt,
            long version,
            List<AdminBugDuplicate> duplicates,
            List<AdminBugLikely> likely,
            List<AdminBugAssignee> assignees,
            List<AdminBugFile> attachments) {}

    /** What an admin decides. Each is the whole value: leaving one out clears it. */
    record AdminBugChange(
            @NotBlank @Schema(allowableValues = {"critical", "major", "minor", "trivial"})
            String severity,

            @NotBlank String state,

            @Nullable @Size(max = 500) @com.idleo.controlplane.NoContactDetails
            String reason,

            @Nullable @Size(max = 64) String fixedIn,
            @Nullable @Size(max = 60) String area,
            @Nullable UUID assignee,
            @Nullable UUID duplicateOf,
            @Nullable @Size(max = 200) String link) {}

    /**
     * The reports, the most severe first; {@code q} is a number or words of the title; the other parameters narrow by
     * column.
     */
    @RequiresPermission(AdminPermission.BUGS_READ)
    @AdminList("bugs")
    @GetMapping
    AdminBugPage list(
            @RequestParam(required = false) @Nullable @Size(max = 100) String q,
            @RequestParam(required = false) @Nullable String severity,
            @RequestParam(required = false) @Nullable String state,
            @RequestParam(required = false) @Nullable @Size(max = 60) String area,
            @RequestParam(required = false) @Nullable UUID assignee,
            @RequestParam(required = false) @Min(1) @Max(1_000_000) @Nullable Integer reported,
            @RequestParam(required = false) @Min(0) @Max(3650) @Nullable Integer olderThanDays,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var words = q == null || q.isBlank() ? null : q.strip();
        var number = words == null ? null : NUMBER.matcher(words);
        boolean numbered = number != null && number.matches();
        var page = LIST.page(
                jdbc,
                AdminListing.Asked.of(
                        sort,
                        "severity",
                        blank(severity),
                        "state",
                        blank(state),
                        "area",
                        blank(area),
                        "assignee",
                        assignee,
                        "number",
                        numbered ? Long.valueOf(number.group(1)) : null,
                        "words",
                        numbered ? null : words,
                        "reported",
                        reported,
                        "before",
                        olderThanDays == null
                                ? null
                                : Timestamp.from(clock.instant().minus(Duration.ofDays(olderThanDays)))),
                cursor,
                limit,
                (rs, n) -> new AdminBugRow(
                        rs.getObject("ticket_id", UUID.class),
                        rs.getLong("number"),
                        rs.getString("title"),
                        rs.getString("severity"),
                        rs.getString("state"),
                        rs.getString("area"),
                        rs.getLong("reported"),
                        rs.getObject("assignee", UUID.class),
                        rs.getObject("duplicate_of", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant()));
        return new AdminBugPage(page.rows(), page.nextCursor());
    }

    @RequiresPermission(AdminPermission.BUGS_READ)
    @GetMapping("/{id}")
    AdminBug get(@PathVariable UUID id) {
        var bug = bugs.find(id).orElseThrow(AdminBugsController::missing);
        var ticket = tickets.find(id).orElseThrow(AdminBugsController::missing);
        var messages = tickets.messages(id);
        var context = bug.context();
        return new AdminBug(
                id,
                ticket.number(),
                ticket.userId(),
                bug.title(),
                messages.isEmpty() ? "" : messages.getFirst().body(),
                bug.stops(),
                bug.expected(),
                bug.steps(),
                new AdminBugContext(
                        context.page(),
                        context.site(),
                        context.appVersion(),
                        context.browser(),
                        context.system(),
                        context.windowSize(),
                        context.language(),
                        context.errorType(),
                        context.traceId()),
                bug.severity(),
                bug.state(),
                bug.reason(),
                bug.fixedIn(),
                bug.area(),
                bug.assignee(),
                bug.duplicateOf() == null ? null : named(bug.duplicateOf()),
                bug.link(),
                bug.createdAt(),
                bug.updatedAt(),
                bug.version(),
                bugs.duplicates(id).stream().map(this::named).toList(),
                bugs.likely(id).stream()
                        .map(one -> new AdminBugLikely(
                                one.ticketId(),
                                one.number(),
                                one.title(),
                                one.state(),
                                one.sameError(),
                                one.samePage()))
                        .toList(),
                access.mentionable().stream()
                        .filter(admin -> access.permissions(admin.id()).contains(AdminPermission.BUGS_MANAGE))
                        .map(admin -> new AdminBugAssignee(admin.id(), admin.name()))
                        .toList(),
                attachments.of(id).stream()
                        .map(file -> new AdminBugFile(file.id(), file.kind(), file.name(), file.sizeBytes()))
                        .toList());
    }

    /** A link that downloads one of the report's files; never shown in the browser. */
    @RequiresPermission(AdminPermission.BUGS_READ)
    @GetMapping("/{id}/attachments/{attachment}")
    AdminTicketsController.AdminFileLink attachment(@PathVariable UUID id, @PathVariable UUID attachment) {
        bugs.find(id).orElseThrow(AdminBugsController::missing);
        var link = attachments.link(id, attachment);
        return new AdminTicketsController.AdminFileLink(link.url(), link.expiresAt());
    }

    /**
     * The admin's decision. A fixed or closed report's conversation is resolved, with those of its duplicates. Audited.
     */
    @RequiresPermission(value = AdminPermission.BUGS_MANAGE, record = "bug")
    @PostMapping("/{id}")
    AdminBug change(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminBugChange request) {
        bugs.change(
                id,
                new Bugs.Change(
                        request.severity(),
                        request.state(),
                        request.reason(),
                        request.fixedIn(),
                        request.area(),
                        request.assignee(),
                        request.duplicateOf(),
                        request.link()),
                audit.admin(admin));
        return get(id);
    }

    private AdminBugDuplicate named(UUID ticket) {
        return new AdminBugDuplicate(
                ticket,
                tickets.find(ticket).orElseThrow(AdminBugsController::missing).number(),
                bugs.find(ticket).orElseThrow(AdminBugsController::missing).title());
    }

    private static ApiProblem missing() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's no such bug.");
    }

    private static @Nullable String blank(@Nullable String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
