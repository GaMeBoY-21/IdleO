package com.idleo.controlplane.messaging.internal;

import static java.util.stream.Collectors.toList;

import com.idleo.controlplane.AccountWarnings;
import com.idleo.controlplane.AdminList;
import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.PersonalDataAccess;
import com.idleo.controlplane.identity.Usernames;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reports of messages, for Trust &amp; Safety (ADR 0078). A report is the only way into a thread: its page shows who
 * reported whom and why, and the thread itself only once the admin gives a reason, which goes in the access log with
 * their name. Actions: hide a message, warn the reported person, stop them sending for a while, or resolve. A suspension
 * is the ladder's, on the person's page. Each is one at a time: nothing here is bulk.
 */
@RestController
@RequestMapping("/admin/v1")
@ConditionalOnWebApplication
class AdminMessageReportsController {

    /** The list, its filters, orders and CSV (ADR 0052): the oldest open report first. */
    static final AdminListing LIST = AdminListing.of("message-reports", AdminPermission.MESSAGES_READ, true)
            .select("""
                    r.id, r.thread_id, r.message_id, r.reporter, r.reason, r.created_at, r.state, r.outcome,
                    r.resolved_at, case when r.reporter = 'renter' then t.host_id else t.renter_id end as reported""")
            .from("messaging.reports r join messaging.threads t on t.id = r.thread_id")
            .id("r.id")
            .sort("createdAt", AdminListing.Type.UUID, "r.id")
            .sortedBy("createdAt", false)
            .filter("state", "r.state = cast(:state as text)")
            .filter("reason", "r.reason = cast(:reason as text)")
            .filter("user", "(t.renter_id = cast(:user as uuid) or t.host_id = cast(:user as uuid))")
            .csv("id", "r.id")
            .csv("threadId", "r.thread_id")
            .csv("reporter", "r.reporter")
            .csv("reason", "r.reason")
            .csv("state", "r.state")
            .csv("outcome", "r.outcome")
            .csv("createdAt", "r.created_at")
            .noBulk("Each report is decided on its own, after reading the thread.")
            .build();

    /** The most a restriction lasts. */
    static final int LONGEST_RESTRICTION_DAYS = 90;

    /** What resolving says was done, when it isn't a warning or a restriction (those have their own actions). */
    static final Set<String> RESOLVED_AS = Set.of("no_action", "hidden", "suspended");

    /**
     * One report in the list.
     *
     * @param reporter the side that reported, {@code renter} or {@code host}
     * @param reported the account reported: the other side
     */
    record AdminMessageReportRow(
            UUID id,
            UUID threadId,
            @Nullable UUID messageId,
            String reporter,
            UUID reported,
            String reason,
            Instant createdAt,
            String state,
            @Nullable String outcome,
            @Nullable Instant resolvedAt) {}

    record AdminMessageReportPage(
            List<AdminMessageReportRow> reports, @Nullable String nextCursor) {}

    /**
     * A side of the thread, as the console names it: the account and its username.
     *
     * @param restrictedUntil when their restriction on sending ends, if one is in force
     * @param restrictionVersion that restriction's version, for {@code If-Match} when it's lifted
     */
    record AdminMessagesParty(
            UUID id,
            @Nullable String username,
            boolean deleted,
            @Nullable Instant restrictedUntil,
            @Nullable Long restrictionVersion) {}

    /**
     * One report, without the thread: that takes a reason.
     *
     * @param renter the renter's side
     * @param host the host's side (the account that owns the laptops)
     */
    record AdminMessageReport(
            UUID id,
            UUID threadId,
            @Nullable UUID messageId,
            String reporter,
            UUID reported,
            String reason,
            @Nullable String details,
            Instant createdAt,
            String state,
            @Nullable String outcome,
            @Nullable Instant resolvedAt,
            AdminMessagesParty renter,
            AdminMessagesParty host,
            long version) {}

    /** A side's reaction to a message. */
    record AdminMessageReaction(String side, String emoji) {}

    /**
     * Words a message had before its writer changed them ({@code edited}) or deleted it for both ({@code deleted}).
     *
     * @param replacedAt when they stopped being shown
     */
    record AdminMessageVersion(String why, String body, Instant replacedAt) {}

    /**
     * One message, hidden and deleted ones too, with the version that hiding it needs.
     *
     * @param body its words now; empty once deleted or erased
     * @param replyTo the message it quotes
     * @param versions what it said before, oldest first; deleted words are emptied 30 days after, unless a report is open
     */
    record AdminThreadMessage(
            UUID id,
            String sender,
            String kind,
            String body,
            @Nullable UUID sessionId,
            Instant createdAt,
            @Nullable Instant hiddenAt,
            boolean reported,
            long version,
            @Nullable Instant editedAt,
            @Nullable Instant deletedAt,
            @Nullable UUID replyTo,
            List<AdminMessageReaction> reactions,
            List<AdminMessageVersion> versions) {}

    /** The sessions between them, and what was written, newest first. */
    record AdminMessageThread(UUID id, List<Conversations.SessionChip> sessions, List<AdminThreadMessage> messages) {}

    /** Why the admin reads the thread: in the access log beside their name. */
    record AdminReadThread(@NotBlank @Size(max = 500) String reason) {}

    record AdminHideMessage(@NotBlank @Size(max = 500) String reason) {}

    /** {@code outcome}: no_action, hidden or suspended (after the ladder, on the person's page). */
    record AdminResolveMessageReport(
            @NotBlank String outcome,
            @NotBlank @Size(max = 500) String reason) {}

    record AdminWarnForMessages(@NotBlank @Size(max = 500) String reason) {}

    record AdminRestrictMessages(
            @NotNull @Min(1) @Max(LONGEST_RESTRICTION_DAYS) Integer days,
            @NotBlank @Size(max = 500) String reason) {}

    record AdminLiftMessageRestriction(
            @NotBlank @Size(max = 500) String reason) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final MessageReports reports;
    private final Conversations conversations;
    private final Usernames usernames;
    private final AuditTrail audit;
    private final AccountWarnings warnings;
    private final MessageStreams streams;
    private final PersonalDataAccess accessLog;
    private final MessageSeal seal;

    AdminMessageReportsController(
            JdbcClient jdbc,
            Clock clock,
            TransactionTemplate transactions,
            MessageReports reports,
            Conversations conversations,
            Usernames usernames,
            AuditTrail audit,
            AccountWarnings warnings,
            MessageStreams streams,
            PersonalDataAccess accessLog,
            MessageSeal seal) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.transactions = transactions;
        this.reports = reports;
        this.conversations = conversations;
        this.usernames = usernames;
        this.audit = audit;
        this.warnings = warnings;
        this.streams = streams;
        this.accessLog = accessLog;
        this.seal = seal;
    }

    /** Filters: {@code state} open or resolved, {@code reason}, {@code user} either side. */
    @RequiresPermission(AdminPermission.MESSAGES_READ)
    @AdminList("message-reports")
    @GetMapping("/message-reports")
    AdminMessageReportPage list(
            @RequestParam(required = false) @Nullable String state,
            @RequestParam(required = false) @Nullable String reason,
            @RequestParam(required = false) @Nullable UUID user,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var page = LIST.page(
                jdbc,
                AdminListing.Asked.of(sort, "state", state, "reason", reason, "user", user),
                cursor,
                limit,
                (rs, n) -> {
                    var resolved = rs.getTimestamp("resolved_at");
                    return new AdminMessageReportRow(
                            rs.getObject("id", UUID.class),
                            rs.getObject("thread_id", UUID.class),
                            rs.getObject("message_id", UUID.class),
                            rs.getString("reporter"),
                            rs.getObject("reported", UUID.class),
                            rs.getString("reason"),
                            rs.getTimestamp("created_at").toInstant(),
                            rs.getString("state"),
                            rs.getString("outcome"),
                            resolved == null ? null : resolved.toInstant());
                });
        return new AdminMessageReportPage(page.rows(), page.nextCursor());
    }

    /** One report: who reported whom, why, and how it ended. Not the thread. */
    @RequiresPermission(AdminPermission.MESSAGES_READ)
    @GetMapping("/message-reports/{id}")
    AdminMessageReport get(@PathVariable UUID id) {
        var report = reports.find(id).orElseThrow(AdminMessageReportsController::notFound);
        var thread = conversations.thread(report.threadId()).orElseThrow(AdminMessageReportsController::notFound);
        var shown = usernames.shown(List.of(thread.renterId(), thread.hostId()));
        return new AdminMessageReport(
                report.id(),
                report.threadId(),
                report.messageId(),
                report.reporter().value(),
                report.reported(),
                report.reason(),
                report.details(),
                report.createdAt(),
                report.state(),
                report.outcome(),
                report.resolvedAt(),
                party(thread.renterId(), shown.get(thread.renterId())),
                party(thread.hostId(), shown.get(thread.hostId())),
                report.version());
    }

    /**
     * The reported thread, hidden, edited and deleted messages too: in both people's access log, with the admin and their reason, before
     * anything is shown. Every reading is logged, the same admin's again too. Its answer is never kept for a repeat
     * ({@code shownOnce}): the words stay sealed at rest (ADR 0079), and a repeat can't be answered without the log.
     */
    @RequiresPermission(value = AdminPermission.MESSAGES_READ, shownOnce = true)
    @PostMapping("/message-reports/{id}/thread")
    AdminMessageThread readThread(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReadThread request) {
        var report = reports.find(id).orElseThrow(AdminMessageReportsController::notFound);
        var thread = conversations.thread(report.threadId()).orElseThrow(AdminMessageReportsController::notFound);
        return transactions.execute(status -> {
            // Both people's words, so the reading is in each one's access log.
            for (var person : List.of(thread.renterId(), thread.hostId())) {
                accessLog.read(
                        admin, person, "message_thread", report.threadId().toString(), request.reason());
            }
            var lines = conversations.messages(report.threadId(), null, 200, null);
            var reactions = reactions(report.threadId());
            var versions = versions(report.threadId());
            return new AdminMessageThread(
                    report.threadId(),
                    conversations.chips(report.threadId()),
                    lines.stream()
                            .map(line -> new AdminThreadMessage(
                                    line.id(),
                                    line.sender().value(),
                                    line.kind(),
                                    line.body(),
                                    line.sessionId(),
                                    line.createdAt(),
                                    line.hiddenAt(),
                                    line.id().equals(report.messageId()),
                                    line.version(),
                                    line.editedAt(),
                                    line.deletedAt(),
                                    line.replyTo(),
                                    reactions.getOrDefault(line.id(), List.of()),
                                    versions.getOrDefault(line.id(), List.of())))
                            .toList());
        });
    }

    private Map<UUID, List<AdminMessageReaction>> reactions(UUID threadId) {
        return jdbc
                .sql("select message_id, side, emoji from messaging.reactions where thread_id = :thread"
                        + " order by reacted_at")
                .param("thread", threadId)
                .query((rs, n) -> Map.entry(
                        rs.getObject("message_id", UUID.class),
                        new AdminMessageReaction(rs.getString("side"), rs.getString("emoji"))))
                .list()
                .stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, toList())));
    }

    private Map<UUID, List<AdminMessageVersion>> versions(UUID threadId) {
        return jdbc
                .sql("select id, message_id, why, body_sealed, replaced_at from messaging.message_versions"
                        + " where thread_id = :thread order by replaced_at, id")
                .param("thread", threadId)
                .query((rs, n) -> {
                    var message = rs.getObject("message_id", UUID.class);
                    return Map.entry(
                            message,
                            new AdminMessageVersion(
                                    rs.getString("why"),
                                    seal.openVersion(
                                            threadId,
                                            message,
                                            rs.getObject("id", UUID.class),
                                            rs.getBytes("body_sealed")),
                                    rs.getTimestamp("replaced_at").toInstant()));
                })
                .list()
                .stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, toList())));
    }

    /** Hides one message of the reported thread from both sides; it's kept for the report and an appeal. */
    @RequiresPermission(value = AdminPermission.MESSAGES_MODERATE, record = "message")
    @PostMapping("/message-reports/{id}/messages/{messageId}/hide")
    AdminMessageReport hide(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @PathVariable UUID messageId,
            @Valid @RequestBody AdminHideMessage request) {
        var report = reports.find(id).orElseThrow(AdminMessageReportsController::notFound);
        var thread = conversations.thread(report.threadId()).orElseThrow(AdminMessageReportsController::notFound);
        transactions.executeWithoutResult(status -> {
            if (!conversations.hide(report.threadId(), messageId, admin.id(), request.reason())) {
                throw ApiProblem.of(Problem.NOT_FOUND, "There's no such message in this conversation.");
            }
            audit.record(new AuditTrail.Entry(
                    audit.admin(admin),
                    "messages.hide",
                    "message",
                    messageId.toString(),
                    request.reason(),
                    null,
                    Map.of("report", report.id())));
        });
        streams.changed(Set.of(thread.renterId(), thread.hostId()));
        return get(id);
    }

    /** Decides the report without a warning or a restriction: nothing needed, a message hidden, or the ladder used. */
    @RequiresPermission(value = AdminPermission.MESSAGES_MODERATE, record = "message-report")
    @PostMapping("/message-reports/{id}/resolve")
    AdminMessageReport resolve(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminResolveMessageReport request) {
        if (!RESOLVED_AS.contains(request.outcome())) {
            throw ApiProblem.invalid(
                    "outcome", "Resolve as no_action, hidden or suspended; warn and restrict have their own actions.");
        }
        reports.find(id).orElseThrow(AdminMessageReportsController::notFound);
        transactions.executeWithoutResult(status -> resolved(admin, id, request.outcome(), request.reason()));
        return get(id);
    }

    /** Warns the reported person from the ladder's messages template, and decides the report as warned. */
    @RequiresPermission(value = AdminPermission.MESSAGES_MODERATE, record = "message-report")
    @PostMapping("/message-reports/{id}/warn")
    AdminMessageReport warn(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminWarnForMessages request) {
        var report = reports.find(id).orElseThrow(AdminMessageReportsController::notFound);
        var template = (report.reporter() == Party.RENTER ? "host" : "renter") + "-messages-warn";
        transactions.executeWithoutResult(status -> {
            resolved(admin, id, "warned", request.reason());
            warnings.warn(report.reported(), template, request.reason(), admin.id());
        });
        return get(id);
    }

    /**
     * Stops the reported person sending, in every thread, for 1 to 90 days, and decides the report as restricted. They
     * still read. A second restriction replaces the first.
     */
    @RequiresPermission(value = AdminPermission.MESSAGES_MODERATE, record = "message-report")
    @PostMapping("/message-reports/{id}/restrict")
    AdminMessageReport restrict(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminRestrictMessages request) {
        var report = reports.find(id).orElseThrow(AdminMessageReportsController::notFound);
        var until = clock.instant().plus(Duration.ofDays(request.days()));
        transactions.executeWithoutResult(status -> {
            resolved(admin, id, "restricted", request.reason());
            conversations.restrict(report.reported(), until, request.reason(), admin.id());
            audit.record(new AuditTrail.Entry(
                    audit.admin(admin),
                    "messages.restrict",
                    "user",
                    report.reported().toString(),
                    request.reason(),
                    null,
                    Map.of("until", until.toString(), "report", report.id())));
        });
        return get(id);
    }

    /** Lets a restricted person send again before their restriction ends. */
    @RequiresPermission(value = AdminPermission.MESSAGES_MODERATE, record = "message-restriction")
    @PostMapping("/message-restrictions/{userId}/lift")
    AdminMessagesParty lift(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID userId,
            @Valid @RequestBody AdminLiftMessageRestriction request) {
        transactions.executeWithoutResult(status -> {
            var until = conversations.restrictedUntil(userId).orElse(null);
            if (!conversations.lift(userId)) {
                throw ApiProblem.of(Problem.NOT_FOUND, "They aren't restricted.");
            }
            audit.record(new AuditTrail.Entry(
                    audit.admin(admin),
                    "messages.unrestrict",
                    "user",
                    userId.toString(),
                    request.reason(),
                    until == null ? null : Map.of("until", until.toString()),
                    null));
        });
        return party(userId, usernames.shown(List.of(userId)).get(userId));
    }

    private void resolved(CurrentUser admin, UUID id, String outcome, String reason) {
        reports.resolve(id, outcome, admin.id());
        audit.record(new AuditTrail.Entry(
                audit.admin(admin),
                "messages.resolve",
                "message_report",
                id.toString(),
                reason,
                Map.of("state", "open"),
                Map.of("state", "resolved", "outcome", outcome)));
    }

    private AdminMessagesParty party(UUID account, Usernames.@Nullable Shown shown) {
        var restriction = conversations.restriction(account);
        return new AdminMessagesParty(
                account,
                shown == null ? null : shown.username(),
                shown == null || shown.deleted(),
                restriction.map(Conversations.Restriction::until).orElse(null),
                restriction.map(Conversations.Restriction::version).orElse(null));
    }

    private static ApiProblem notFound() {
        return ApiProblem.of(Problem.NOT_FOUND, "There's no such report.");
    }
}
