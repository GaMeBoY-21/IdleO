package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.AdminAccess;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Bug reports (ADR 0106): a ticket with topic {@code bug} and, beside it, what the person and their browser said and what
 * admins make of it. One number for both. The person sees only received, working on it, fixed or closed.
 */
@Component
class Bugs {

    static final List<String> SEVERITIES = List.of("critical", "major", "minor", "trivial");
    static final List<String> STATES = List.of(
            "new", "confirmed", "in_progress", "fixed", "duplicate", "cannot_reproduce", "not_a_bug", "wont_fix");
    /** Closed without a fix: each says why. */
    static final List<String> CLOSED = List.of("cannot_reproduce", "not_a_bug", "wont_fix");

    static final int TITLE = 100;

    private static final Pattern IDS = Pattern.compile(
            "(?<=/)([0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|[0-9]{2,}|[A-Za-z0-9_-]*[0-9][A-Za-z0-9_-]{15,})(?=/|$)");
    private static final Pattern ERROR_TYPE = Pattern.compile("/problems/[a-z0-9-]{1,60}");
    private static final Pattern TRACE = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern LINK =
            Pattern.compile("https://github\\.com/GaMeBoY-21/IdleO/(commit|issues|pull)/[0-9a-f]{1,40}");

    /**
     * What a person says about a bug, besides what happened. {@code stops}: {@code blocked} (I can't go on), {@code
     * workaround} (I can get round it) or {@code small}. {@code context} is what their browser added, which they saw
     * before sending; null when they left it out.
     */
    record Report(
            @Nullable String stops,
            @Nullable String expected,
            @Nullable String steps,
            @Nullable Context context) {}

    /** Where it happened. Never a cookie, a token, a form's contents or a console's lines. */
    record Context(
            @Nullable String page,
            @Nullable String site,
            @Nullable String appVersion,
            @Nullable String browser,
            @Nullable String system,
            @Nullable String windowSize,
            @Nullable String language,
            @Nullable String errorType,
            @Nullable String traceId) {}

    /** One bug as kept. */
    record Bug(
            UUID ticketId,
            String title,
            @Nullable String stops,
            @Nullable String expected,
            @Nullable String steps,
            Context context,
            String severity,
            String state,
            @Nullable String reason,
            @Nullable String fixedIn,
            @Nullable String area,
            @Nullable UUID assignee,
            @Nullable UUID duplicateOf,
            @Nullable String link,
            Instant createdAt,
            Instant updatedAt,
            long version) {}

    /** What an admin sets. Each is the whole value: null clears it. */
    record Change(
            String severity,
            String state,
            @Nullable String reason,
            @Nullable String fixedIn,
            @Nullable String area,
            @Nullable UUID assignee,
            @Nullable UUID duplicateOf,
            @Nullable String link) {}

    /** A report that may be the same bug. */
    record Likely(UUID ticketId, long number, String title, String state, boolean sameError, boolean samePage) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final AuditTrail audit;
    private final AdminAccess access;

    Bugs(JdbcClient jdbc, TransactionTemplate transactions, Clock clock, AuditTrail audit, AdminAccess access) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
        this.audit = audit;
        this.access = access;
    }

    /** The title of a report: its subject line, else its first words. */
    static String title(@Nullable String subject, String message) {
        var from = subject == null || subject.isBlank() ? message : subject;
        var line = from.strip().lines().findFirst().orElse("").strip();
        return line.length() <= TITLE ? line : line.substring(0, TITLE - 1).strip() + "…";
    }

    /** A page's path alone: no query, no fragment, and no id of anyone's. */
    static @Nullable String path(@Nullable String page) {
        if (page == null || !page.startsWith("/")) {
            return null;
        }
        var path = page.split("[?#]", 2)[0];
        return kept(IDS.matcher(path).replaceAll(":id"), 120);
    }

    private static @Nullable String kept(@Nullable String value, int most) {
        if (value == null || value.isBlank()) {
            return null;
        }
        var line = value.replaceAll("\\p{Cntrl}", " ").strip();
        return line.length() <= most ? line : line.substring(0, most);
    }

    private static @Nullable String matching(Pattern pattern, @Nullable String value) {
        return value != null && pattern.matcher(value).matches() ? value : null;
    }

    static Context clean(@Nullable Context given) {
        if (given == null) {
            return new Context(null, null, null, null, null, null, null, null, null);
        }
        return new Context(
                path(given.page()),
                kept(given.site(), 20),
                kept(given.appVersion(), 64),
                kept(given.browser(), 200),
                kept(given.system(), 80),
                kept(given.windowSize(), 20),
                kept(given.language(), 35),
                matching(ERROR_TYPE, given.errorType()),
                matching(TRACE, given.traceId()));
    }

    /** A new bug beside its ticket, in the ticket's transaction. Its severity starts from the person's answer. */
    @Transactional(propagation = Propagation.MANDATORY)
    void create(UUID ticket, String title, @Nullable Report report) {
        var stops = report == null ? null : blank(report.stops());
        var severity = stops == null
                ? "minor"
                : switch (stops) {
                    case "blocked" -> "critical";
                    case "workaround" -> "major";
                    case "small" -> "minor";
                    default -> throw ApiProblem.invalid("stops", "blocked, workaround or small.");
                };
        var context = clean(report == null ? null : report.context());
        var now = Timestamp.from(clock.instant());
        jdbc.sql("""
                        insert into support.bugs
                            (ticket_id, title, stops, expected, steps, page, site, app_version, browser, system,
                             window_size, language, error_type, trace_id, severity, state, area, created_at, updated_at)
                        values (:ticket, :title, :stops, :expected, :steps, :page, :site, :version, :browser, :system,
                                :window, :language, :error, :trace, :severity, 'new', :area, :now, :now)
                        """)
                .param("ticket", ticket)
                .param("title", title)
                .param("stops", stops)
                .param("expected", report == null ? null : blank(report.expected()))
                .param("steps", report == null ? null : blank(report.steps()))
                .param("page", context.page())
                .param("site", context.site())
                .param("version", context.appVersion())
                .param("browser", context.browser())
                .param("system", context.system())
                .param("window", context.windowSize())
                .param("language", context.language())
                .param("error", context.errorType())
                .param("trace", context.traceId())
                .param("severity", severity)
                .param("area", area(context))
                .param("now", now)
                .update();
    }

    /** The affected area as first read from where it happened; an admin can change it. */
    private static @Nullable String area(Context context) {
        if (context.page() == null) {
            return null;
        }
        var parts = context.page().split("/");
        var first = parts.length > 1 ? parts[1] : "home";
        return context.site() == null ? first : context.site() + " / " + first;
    }

    private static @Nullable String blank(@Nullable String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    Optional<Bug> find(UUID ticket) {
        return jdbc.sql("select * from support.bugs where ticket_id = :ticket")
                .param("ticket", ticket)
                .query(Bugs::bug)
                .optional();
    }

    private static Bug bug(ResultSet rs, int row) throws SQLException {
        return new Bug(
                rs.getObject("ticket_id", UUID.class),
                rs.getString("title"),
                rs.getString("stops"),
                rs.getString("expected"),
                rs.getString("steps"),
                new Context(
                        rs.getString("page"),
                        rs.getString("site"),
                        rs.getString("app_version"),
                        rs.getString("browser"),
                        rs.getString("system"),
                        rs.getString("window_size"),
                        rs.getString("language"),
                        rs.getString("error_type"),
                        rs.getString("trace_id")),
                rs.getString("severity"),
                rs.getString("state"),
                rs.getString("reason"),
                rs.getString("fixed_in"),
                rs.getString("area"),
                rs.getObject("assignee", UUID.class),
                rs.getObject("duplicate_of", UUID.class),
                rs.getString("link"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getLong("version"));
    }

    /**
     * What the person sees of their report: {@code received}, {@code working}, {@code fixed} or {@code closed}. A
     * duplicate shows its main report's.
     */
    Optional<String> progress(UUID ticket) {
        return find(ticket).map(bug -> {
            var shown =
                    bug.duplicateOf() == null ? bug : find(bug.duplicateOf()).orElse(bug);
            return switch (shown.state()) {
                case "confirmed", "in_progress" -> "working";
                case "fixed" -> "fixed";
                case "cannot_reproduce", "not_a_bug", "wont_fix" -> "closed";
                default -> "received";
            };
        });
    }

    /** The reports marked as duplicates of this one. */
    List<UUID> duplicates(UUID ticket) {
        return jdbc.sql("select ticket_id from support.bugs where duplicate_of = :ticket order by created_at")
                .param("ticket", ticket)
                .query(UUID.class)
                .list();
    }

    /**
     * Likely the same bug: those with the same error, page and version first, then by how alike their titles are. The
     * admin decides.
     */
    List<Likely> likely(UUID ticket) {
        return find(ticket)
                .map(bug -> jdbc.sql("""
                                select b.ticket_id, t.number, b.title, b.state,
                                       coalesce(b.error_type = cast(:error as text), false) as same_error,
                                       coalesce(b.page = cast(:page as text), false) as same_page,
                                       coalesce(b.app_version = cast(:version as text), false) as same_version,
                                       public.similarity(b.title, :title) as alike
                                from support.bugs b join support.tickets t on t.id = b.ticket_id
                                where b.ticket_id <> :ticket and b.state <> 'duplicate'
                                  and (b.error_type = cast(:error as text) or b.page = cast(:page as text)
                                       or public.similarity(b.title, :title) > 0.15)
                                order by same_error desc, same_page desc, same_version desc, alike desc, b.created_at
                                limit 5
                                """)
                        .param("ticket", ticket)
                        .param("error", bug.context().errorType())
                        .param("page", bug.context().page())
                        .param("version", bug.context().appVersion())
                        .param("title", bug.title())
                        .query((rs, n) -> new Likely(
                                rs.getObject("ticket_id", UUID.class),
                                rs.getLong("number"),
                                rs.getString("title"),
                                rs.getString("state"),
                                rs.getBoolean("same_error"),
                                rs.getBoolean("same_page")))
                        .list())
                .orElseGet(List::of);
    }

    /**
     * An admin's change: severity, state and the rest. Closing without a fix says why; a fix says which release takes
     * it; a duplicate names its main report, and its own duplicates move to that one. A fixed or closed report's
     * conversation, and its duplicates', is resolved; one taken up again is open.
     *
     * @return the tickets whose people have just been given an ending to hear about: this one and its duplicates
     */
    List<UUID> change(UUID ticket, Change change, AuditTrail.Actor admin) {
        if (!SEVERITIES.contains(change.severity())) {
            throw ApiProblem.invalid("severity", "critical, major, minor or trivial.");
        }
        if (!STATES.contains(change.state())) {
            throw ApiProblem.invalid("state", "isn't a bug's state.");
        }
        if (CLOSED.contains(change.state()) && blank(change.reason()) == null) {
            throw ApiProblem.invalid("reason", "Say why it's closed.");
        }
        if (change.state().equals("fixed") && blank(change.fixedIn()) == null) {
            throw ApiProblem.invalid("fixedIn", "Say which release takes the fix.");
        }
        if (change.state().equals("duplicate") != (change.duplicateOf() != null)) {
            throw ApiProblem.invalid("duplicateOf", "A duplicate names its main report, and nothing else does.");
        }
        var link = blank(change.link());
        if (link != null && matching(LINK, link) == null) {
            throw ApiProblem.invalid("link", "A commit, issue or pull request of IdleO on GitHub.");
        }
        if (change.assignee() != null && !access.permissions(change.assignee()).contains(AdminPermission.BUGS_MANAGE)) {
            throw ApiProblem.invalid("assignee", "Choose an admin who works on bugs.");
        }
        return transactions.execute(status -> {
            var before = find(ticket).orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such bug."));
            if (change.duplicateOf() != null) {
                var main = change.duplicateOf().equals(ticket) ? Optional.<Bug>empty() : find(change.duplicateOf());
                if (main.filter(bug -> !bug.state().equals("duplicate")).isEmpty()) {
                    throw ApiProblem.invalid("duplicateOf", "Choose another report that isn't itself a duplicate.");
                }
                jdbc.sql("update support.bugs set duplicate_of = :main, updated_at = :now where duplicate_of = :ticket")
                        .param("main", change.duplicateOf())
                        .param("now", Timestamp.from(clock.instant()))
                        .param("ticket", ticket)
                        .update();
            }
            var now = Timestamp.from(clock.instant());
            jdbc.sql("""
                            update support.bugs
                            set severity = :severity, state = :state, reason = :reason, fixed_in = :fixed, area = :area,
                                assignee = :assignee, duplicate_of = :main, link = :link, updated_at = :now
                            where ticket_id = :ticket
                            """)
                    .param("severity", change.severity())
                    .param("state", change.state())
                    .param("reason", CLOSED.contains(change.state()) ? blank(change.reason()) : null)
                    .param("fixed", change.state().equals("fixed") ? blank(change.fixedIn()) : null)
                    .param("area", kept(change.area(), 60))
                    .param("assignee", change.assignee())
                    .param("main", change.duplicateOf())
                    .param("link", link)
                    .param("now", now)
                    .param("ticket", ticket)
                    .update();
            boolean ends = change.state().equals("fixed") || CLOSED.contains(change.state());
            boolean ended = before.state().equals("fixed") || CLOSED.contains(before.state());
            var affected = new java.util.ArrayList<UUID>();
            affected.add(ticket);
            affected.addAll(duplicates(ticket));
            var told = List.<UUID>of();
            if (ends && !change.state().equals(before.state())) {
                told = List.copyOf(affected);
                conversations(affected, "resolved", now);
            } else if (ended && !ends && !change.state().equals("duplicate")) {
                conversations(affected, "open", now);
            }
            var was = new java.util.LinkedHashMap<String, String>();
            was.put("state", before.state());
            was.put("severity", before.severity());
            was.put("assignee", Objects.toString(before.assignee(), ""));
            audit.record(new AuditTrail.Entry(
                    admin,
                    "bug.change",
                    "ticket",
                    ticket.toString(),
                    change.reason() == null ? "changed a bug report" : change.reason(),
                    was,
                    Map.of(
                            "state", change.state(),
                            "severity", change.severity(),
                            "assignee", Objects.toString(change.assignee(), ""))));
            return told;
        });
    }

    private void conversations(List<UUID> tickets, String status, Timestamp now) {
        jdbc.sql("""
                        update support.tickets
                        set status = :status, updated_at = :now,
                            resolved_at = case when :status = 'resolved' then coalesce(resolved_at, :now) end
                        where id in (:ids)
                        """)
                .param("status", status)
                .param("now", now)
                .param("ids", tickets)
                .update();
    }
}
