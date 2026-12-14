package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.WorkQueue;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reports of a thread or a message in it (ADR 0078), and the work queue they make for Trust &amp; Safety: each is due in
 * a day ({@code message-report} in the Owner's table of targets). A report is the only way an admin reads a thread.
 */
@Component
class MessageReports implements WorkQueue {

    static final Set<String> REASONS = Set.of("spam", "abuse", "pay_outside", "unsafe_or_illegal", "other");

    static final Set<String> OUTCOMES = Set.of("no_action", "hidden", "warned", "restricted", "suspended");

    /**
     * One report.
     *
     * @param reporter the side that reported
     * @param reported the account reported: the other side
     */
    record Report(
            UUID id,
            UUID threadId,
            @Nullable UUID messageId,
            Party reporter,
            UUID reported,
            String reason,
            @Nullable String details,
            Instant createdAt,
            String state,
            @Nullable String outcome,
            @Nullable Instant resolvedAt,
            long version) {}

    private final JdbcClient jdbc;
    private final Clock clock;
    private final IdGenerator ids;

    MessageReports(JdbcClient jdbc, Clock clock, IdGenerator ids) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.ids = ids;
    }

    /**
     * Reports the thread, or one of the other side's messages in it. One open report a side: a second while the first
     * waits is {@code report-already-open}.
     */
    UUID report(
            Conversations.Mine mine, UUID reporter, String reason, @Nullable UUID messageId, @Nullable String details) {
        if (!REASONS.contains(reason)) {
            throw ApiProblem.invalid("reason", "Pick one of the reasons.");
        }
        if (messageId != null) {
            var theirs = jdbc.sql("""
                            select exists (select 1 from messaging.messages
                                           where id = :id and thread_id = :thread and sender = :sender)""")
                    .param("id", messageId)
                    .param("thread", mine.id())
                    .param("sender", mine.me().other().value())
                    .query(Boolean.class)
                    .single();
            if (!theirs) {
                throw ApiProblem.invalid("messageId", "That isn't one of their messages in this conversation.");
            }
        }
        var open = jdbc.sql("""
                        select exists (select 1 from messaging.reports
                                       where thread_id = :thread and reporter = :side and state = 'open')""")
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .query(Boolean.class)
                .single();
        if (open) {
            throw ApiProblem.of(
                    Problem.REPORT_ALREADY_OPEN, "You've already reported this conversation, and we're looking at it.");
        }
        var id = ids.newId();
        jdbc.sql("""
                        insert into messaging.reports (id, thread_id, message_id, reporter, reporter_id, reason, details,
                                                       created_at)
                        values (:id, :thread, :message, :side, :reporter, :reason, :details, :now)""")
                .param("id", id)
                .param("thread", mine.id())
                .param("message", messageId)
                .param("side", mine.me().value())
                .param("reporter", reporter)
                .param("reason", reason)
                .param("details", details == null || details.isBlank() ? null : details.strip())
                .param("now", Timestamp.from(clock.instant()))
                .update();
        return id;
    }

    Optional<Report> find(UUID id) {
        return jdbc.sql(SELECT + " where r.id = :id")
                .param("id", id)
                .query(MessageReports::report)
                .optional();
    }

    /** Decides the report: what was done about it. */
    void resolve(UUID id, String outcome, UUID admin) {
        if (!OUTCOMES.contains(outcome)) {
            throw ApiProblem.invalid("outcome", "Say what was done: one of " + String.join(", ", OUTCOMES) + ".");
        }
        var changed = jdbc.sql("""
                        update messaging.reports set state = 'resolved', outcome = :outcome, resolved_at = :now,
                                                     resolved_by = :admin
                        where id = :id and state = 'open'""")
                .param("outcome", outcome)
                .param("now", Timestamp.from(clock.instant()))
                .param("admin", admin)
                .param("id", id)
                .update();
        if (changed == 0) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "That report is already decided.");
        }
    }

    @Override
    public String type() {
        return "message-report";
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.MESSAGES_READ;
    }

    @Override
    public List<Item> open() {
        return jdbc
                .sql(SELECT + " where r.state = 'open' order by r.created_at")
                .query(MessageReports::report)
                .list()
                .stream()
                .map(MessageReports::item)
                .toList();
    }

    @Override
    public Optional<Item> find(String sourceId) {
        try {
            return find(UUID.fromString(sourceId))
                    .filter(found -> found.state().equals("open"))
                    .map(MessageReports::item);
        } catch (IllegalArgumentException notOurs) {
            return Optional.empty();
        }
    }

    private static Item item(Report report) {
        return new Item(
                report.id().toString(),
                "user",
                report.reported(),
                report.reported(),
                "A conversation reported for " + report.reason().replace('_', ' '),
                "/admin/message-reports/?id=" + report.id(),
                "message-report",
                report.createdAt(),
                null,
                false,
                null,
                null,
                0,
                "INR",
                false);
    }

    private static final String SELECT = """
            select r.id, r.thread_id, r.message_id, r.reporter, r.reason, r.details, r.created_at, r.state, r.outcome,
                   r.resolved_at, r.version,
                   case when r.reporter = 'renter' then t.host_id else t.renter_id end as reported
            from messaging.reports r join messaging.threads t on t.id = r.thread_id""";

    private static Report report(ResultSet rs, int n) throws SQLException {
        var resolved = rs.getTimestamp("resolved_at");
        return new Report(
                rs.getObject("id", UUID.class),
                rs.getObject("thread_id", UUID.class),
                rs.getObject("message_id", UUID.class),
                Party.of(rs.getString("reporter")),
                rs.getObject("reported", UUID.class),
                rs.getString("reason"),
                rs.getString("details"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getString("state"),
                rs.getString("outcome"),
                resolved == null ? null : resolved.toInstant(),
                rs.getLong("version"));
    }
}
