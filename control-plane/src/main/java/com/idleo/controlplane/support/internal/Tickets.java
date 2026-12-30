package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.AsyncConfiguration;
import com.idleo.controlplane.ContactDetails;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.sessions.SessionOutcomes;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tickets (ADR 0037), every rule in one place: who may name which session or machine, the due date of a privacy
 * request or a grievance, the acknowledgement and every answer owed to the outbox (ADR 0105) in the transaction that
 * saves them, and each admin action audited by id only.
 */
@Service
class Tickets {

    private static final Logger log = LoggerFactory.getLogger(Tickets.class);

    /** The topics, as the forms offer them, with their words. */
    static final Map<String, String> TOPICS = new java.util.LinkedHashMap<>();

    static {
        TOPICS.put("session", "A session");
        TOPICS.put("money", "Money and credit");
        TOPICS.put("hosting", "Hosting");
        TOPICS.put("account", "My account");
        TOPICS.put("privacy", "A privacy request");
        TOPICS.put("report", "Report a problem with a host or renter");
        TOPICS.put("grievance", "A grievance");
    }

    /** The topics a due date is set for. */
    static final List<String> DUE = List.of("privacy", "grievance");

    /** A message sent within this of its page opening wasn't written by a person. */
    static final Duration TOO_FAST = Duration.ofSeconds(3);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final LegalSettings legal;
    private final SessionOutcomes sessions;
    private final HostOwners hosts;
    private final SupportOutbox outbox;
    private final AuditTrail audit;

    Tickets(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            IdGenerator ids,
            Clock clock,
            LegalSettings legal,
            SessionOutcomes sessions,
            HostOwners hosts,
            SupportOutbox outbox,
            AuditTrail audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.legal = legal;
        this.sessions = sessions;
        this.hosts = hosts;
        this.outbox = outbox;
        this.audit = audit;
    }

    record StoredTicket(
            UUID id,
            long number,
            @Nullable UUID userId,
            String topic,
            String status,
            @Nullable String replyTo,
            @Nullable UUID sessionId,
            @Nullable UUID hostId,
            Instant createdAt,
            Instant updatedAt,
            @Nullable Instant dueAt,
            @Nullable Instant resolvedAt,
            long version) {

        boolean overdue(Instant now) {
            return dueAt != null && !status.equals("resolved") && dueAt.isBefore(now);
        }
    }

    record Message(UUID id, String author, String body, Instant createdAt) {}

    /** An admin sends an email that didn't arrive again; audited. */
    void sendAgain(UUID ticketId, UUID emailId, AuditTrail.Actor admin) {
        transactions.executeWithoutResult(tx -> {
            var ticket = find(ticketId).orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such ticket."));
            var email = outbox.find(emailId)
                    .filter(found -> found.ticketId().equals(ticketId))
                    .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such email on this ticket."));
            var latest = outbox.of(ticketId).stream()
                    .filter(other -> other.kind().equals(email.kind())
                            && java.util.Objects.equals(other.messageId(), email.messageId()))
                    .reduce((earlier, later) -> later)
                    .orElseThrow();
            if (!latest.id().equals(email.id()) || !latest.state().equals("failed")) {
                throw ApiProblem.of(Problem.ACTION_REFUSED, "Only an email that didn't arrive can be sent again.");
            }
            outbox.again(email);
            touch(ticket.id(), now());
            audit.record(new AuditTrail.Entry(
                    admin,
                    "ticket.send_again",
                    "ticket",
                    ticket.id().toString(),
                    "sent an email of ticket #" + ticket.number() + " again",
                    Map.of(),
                    Map.of()));
        });
    }

    private void touch(UUID ticket, Instant now) {
        jdbc.sql("update support.tickets set updated_at = :now where id = :id")
                .param("now", Timestamp.from(now))
                .param("id", ticket)
                .update();
    }

    /**
     * What the release before owed an email with (contract): one left unsent at the upgrade is queued in the outbox
     * instead.
     */
    record EmailDue(UUID ticketId, @Nullable UUID answerId) {}

    /** A new ticket, and whether an email saying we have it is coming. */
    record Opened(StoredTicket ticket, boolean emailComing) {}

    record New(
            String topic,
            String message,
            String replyTo,
            @Nullable UUID sessionId,
            @Nullable UUID hostId,
            @Nullable String website,
            long elapsedMs) {}

    private Instant now() {
        return Instant.now(clock);
    }

    /** A new ticket from the Contact page or Account, Help: acknowledged by email, with its number. */
    Opened open(@Nullable UUID userId, New request) {
        if ((request.website() != null && !request.website().isBlank()) || request.elapsedMs() < TOO_FAST.toMillis()) {
            throw ApiProblem.of(Problem.MESSAGE_LOOKS_AUTOMATED, "That was sent faster than a person writes.");
        }
        if (!TOPICS.containsKey(request.topic())) {
            throw ApiProblem.invalid("topic", "Choose one of the topics.");
        }
        if (!ContactDetails.isEmailAddress(request.replyTo())) {
            throw ApiProblem.invalid("replyTo", "Give an email address we can answer.");
        }
        if (request.sessionId() != null
                && (userId == null
                        || sessions.of(request.sessionId())
                                .filter(outcome -> outcome.renterId().equals(userId))
                                .isEmpty())) {
            throw ApiProblem.invalid("sessionId", "Choose one of your own sessions.");
        }
        if (request.hostId() != null && (userId == null || !hosts.owns(userId, request.hostId()))) {
            throw ApiProblem.invalid("hostId", "Choose one of your own laptops.");
        }
        var now = now();
        var due = DUE.contains(request.topic()) ? now.plus(legal.support().responseDue()) : null;
        var opened = transactions.execute(status -> {
            var id = ids.newId();
            jdbc.sql("""
                            insert into support.tickets
                                (id, user_id, topic, status, reply_to, session_id, host_id, created_at, updated_at,
                                 due_at)
                            values (:id, :user, :topic, 'open', :replyTo, :session, :host, :now, :now, :due)
                            """)
                    .param("id", id)
                    .param("user", userId)
                    .param("topic", request.topic())
                    .param("replyTo", request.replyTo().strip())
                    .param("session", request.sessionId())
                    .param("host", request.hostId())
                    .param("now", Timestamp.from(now))
                    .param("due", due == null ? null : Timestamp.from(due))
                    .update();
            message(id, "person", null, request.message(), now);
            var emailComing = outbox.acknowledge(id, userId, request.replyTo());
            return new Opened(find(id).orElseThrow(), emailComing);
        });
        log.info(
                "Ticket {} opened ({})",
                opened.ticket().number(),
                opened.ticket().topic());
        return opened;
    }

    @Async(AsyncConfiguration.NOTICES)
    @TransactionalEventListener
    void on(EmailDue event) {
        var kind = event.answerId() == null ? SupportOutbox.RECEIVED : SupportOutbox.ANSWER;
        transactions.executeWithoutResult(status -> {
            if (find(event.ticketId()).isPresent()
                    && outbox.of(event.ticketId()).stream()
                            .noneMatch(email -> email.kind().equals(kind)
                                    && java.util.Objects.equals(email.messageId(), event.answerId()))) {
                outbox.queue(event.ticketId(), event.answerId(), kind);
            }
        });
    }

    static String due(LegalSettings legal) {
        return legal.support().responseDue().toDays() + " days";
    }

    private UUID message(UUID ticket, String author, @Nullable UUID admin, String body, Instant now) {
        var id = ids.newId();
        jdbc.sql("""
                        insert into support.messages (id, ticket_id, author, admin_id, body, created_at)
                        values (:id, :ticket, :author, :admin, :body, :now)
                        """)
                .param("id", id)
                .param("ticket", ticket)
                .param("author", author)
                .param("admin", admin)
                .param("body", body.strip())
                .param("now", Timestamp.from(now))
                .update();
        return id;
    }

    /** The person adds to their own ticket: it's open again. */
    StoredTicket reply(UUID userId, UUID ticketId, String body) {
        return transactions.execute(status -> {
            var ticket = own(userId, ticketId);
            var now = now();
            message(ticket.id(), "person", null, body, now);
            jdbc.sql("""
                            update support.tickets set status = 'open', resolved_at = null, updated_at = :now
                            where id = :id
                            """)
                    .param("now", Timestamp.from(now))
                    .param("id", ticket.id())
                    .update();
            return find(ticket.id()).orElseThrow();
        });
    }

    /** The person's own ticket; 404 for anyone else's. */
    StoredTicket own(UUID userId, UUID ticketId) {
        return find(ticketId)
                .filter(ticket -> userId.equals(ticket.userId()))
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such message."));
    }

    List<StoredTicket> mine(UUID userId) {
        return jdbc.sql("select * from support.tickets where user_id = :user order by created_at desc limit 100")
                .param("user", userId)
                .query(Tickets::ticket)
                .list();
    }

    Optional<StoredTicket> find(UUID id) {
        return jdbc.sql("select * from support.tickets where id = :id")
                .param("id", id)
                .query(Tickets::ticket)
                .optional();
    }

    List<Message> messages(UUID ticketId) {
        return jdbc.sql("""
                        select id, author, body, created_at from support.messages
                        where ticket_id = :ticket order by created_at, id
                        """)
                .param("ticket", ticketId)
                .query((rs, n) -> new Message(
                        rs.getObject("id", UUID.class),
                        rs.getString("author"),
                        rs.getString("body"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    /**
     * An admin answers: the answer is emailed to the ticket's address with its number in the subject, and the status
     * becomes {@code status} ({@code waiting} for the person, or {@code resolved}). Audited by id.
     */
    StoredTicket answer(UUID ticketId, String body, String status, AuditTrail.Actor admin) {
        if (!List.of("open", "waiting", "resolved").contains(status)) {
            throw ApiProblem.invalid("status", "open, waiting or resolved.");
        }
        return transactions.execute(tx -> {
            var ticket = find(ticketId).orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such ticket."));
            var now = now();
            var answer = message(ticket.id(), "admin", admin.userId(), body, now);
            outbox.queue(ticket.id(), answer, SupportOutbox.ANSWER);
            setStatus(ticket, status, now);
            audit.record(new AuditTrail.Entry(
                    admin,
                    "ticket.answer",
                    "ticket",
                    ticket.id().toString(),
                    "answered ticket #" + ticket.number(),
                    Map.of("status", ticket.status()),
                    Map.of("status", status)));
            return find(ticket.id()).orElseThrow();
        });
    }

    /** An admin changes a ticket's status, with a reason; audited. */
    StoredTicket setStatus(UUID ticketId, String status, String reason, AuditTrail.Actor admin) {
        if (!List.of("open", "waiting", "resolved").contains(status)) {
            throw ApiProblem.invalid("status", "open, waiting or resolved.");
        }
        return transactions.execute(tx -> {
            var ticket = find(ticketId).orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "There's no such ticket."));
            setStatus(ticket, status, now());
            audit.record(new AuditTrail.Entry(
                    admin,
                    "ticket.status",
                    "ticket",
                    ticket.id().toString(),
                    reason,
                    Map.of("status", ticket.status()),
                    Map.of("status", status)));
            return find(ticket.id()).orElseThrow();
        });
    }

    private void setStatus(StoredTicket ticket, String status, Instant now) {
        jdbc.sql("""
                        update support.tickets
                        set status = :status, updated_at = :now,
                            resolved_at = case when :status = 'resolved' then coalesce(resolved_at, :now) end
                        where id = :id
                        """)
                .param("status", status)
                .param("now", Timestamp.from(now))
                .param("id", ticket.id())
                .update();
    }

    static StoredTicket ticket(ResultSet rs, int row) throws SQLException {
        return new StoredTicket(
                rs.getObject("id", UUID.class),
                rs.getLong("number"),
                rs.getObject("user_id", UUID.class),
                rs.getString("topic"),
                rs.getString("status"),
                rs.getString("reply_to"),
                rs.getObject("session_id", UUID.class),
                rs.getObject("host_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                instant(rs.getTimestamp("due_at")),
                instant(rs.getTimestamp("resolved_at")),
                rs.getLong("version"));
    }

    private static @Nullable Instant instant(@Nullable Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
