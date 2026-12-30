package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.AsyncConfiguration;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.JobAges;
import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.notifications.AccountEmails;
import com.idleo.controlplane.notifications.EmailBounced;
import com.idleo.controlplane.notifications.EmailNotSent;
import com.idleo.controlplane.notifications.EmailPriority;
import com.idleo.controlplane.notifications.Letter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Support's outbox (ADR 0105): an email is written with the change that owes it, sent after it commits, retried with
 * backoff and then given up on, and its state is what the console shows beside the message. Its {@code Message-ID} is
 * its row's id, so it's the same email however often it's tried. "Sent" means the mail provider took it.
 *
 * <p>A process that dies after the provider took an email and before saving that can't be told from one that died
 * before: after {@link #CLAIM} it's sent again, under the same Message-ID and idempotency key, which the provider
 * holds for a day. So it falls toward sending: a person may at worst read an answer twice, and never misses one.
 */
@Component
class SupportOutbox {

    private static final Logger log = LoggerFactory.getLogger(SupportOutbox.class);

    static final String JOB = "support-email";
    static final Duration CLAIM = Duration.ofMinutes(5);
    static final int MOST_ATTEMPTS = 10;
    static final Duration LONGEST_WAIT = Duration.ofHours(1);
    static final int AT_ONCE = 20;

    static final String RECEIVED = "received";
    static final String ANSWER = "answer";

    /** A queued email, to send once its transaction has committed. An id only. */
    record Queued(UUID emailId) {}

    /** One row of the outbox. */
    record Email(
            UUID id,
            UUID ticketId,
            @Nullable UUID messageId,
            String kind,
            String state,
            int attempts,
            Instant nextAttemptAt,
            Instant createdAt,
            @Nullable Instant sentAt,
            @Nullable Instant failedAt,
            @Nullable String failure,
            boolean forced) {}

    private static final Pattern OUR_ID = Pattern.compile("<?([0-9a-fA-F-]{36})@[^>]*>?");
    private static final Pattern NUMBER = Pattern.compile("\\(#(\\d{1,12})\\)");

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final LegalSettings legal;
    private final AccountEmails emails;
    private final AccountProfiles profiles;
    private final ApplicationEventPublisher events;
    private final OneAtATime oneAtATime;
    private final JobAges jobs;
    private final MeterRegistry registry;
    private final int acknowledgementsSignedOut;

    SupportOutbox(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            IdGenerator ids,
            Clock clock,
            LegalSettings legal,
            AccountEmails emails,
            AccountProfiles profiles,
            ApplicationEventPublisher events,
            OneAtATime oneAtATime,
            JobAges jobs,
            MeterRegistry registry,
            @Value("${support.acknowledgements-a-day-signed-out}") int acknowledgementsSignedOut) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.legal = legal;
        this.emails = emails;
        this.profiles = profiles;
        this.events = events;
        this.oneAtATime = oneAtATime;
        this.jobs = jobs;
        this.registry = registry;
        this.acknowledgementsSignedOut = acknowledgementsSignedOut;
        jobs.register(JOB);
        Gauge.builder("support.emails.waiting", this::oldestWaiting)
                .description("Seconds the oldest support email due now has waited to be sent")
                .baseUnit("seconds")
                .register(registry);
    }

    private Instant now() {
        return Instant.now(clock);
    }

    /** Owes an email, in the caller's transaction: it's sent once that commits. */
    @Transactional(propagation = Propagation.MANDATORY)
    UUID queue(UUID ticketId, @Nullable UUID messageId, String kind) {
        return insert(ticketId, messageId, kind, false);
    }

    private UUID insert(UUID ticketId, @Nullable UUID messageId, String kind, boolean forced) {
        var id = ids.newId();
        var now = Timestamp.from(now());
        jdbc.sql("""
                        insert into support.emails
                            (id, ticket_id, message_id, kind, state, next_attempt_at, created_at, forced)
                        values (:id, :ticket, :message, :kind, 'queued', :now, :now, :forced)
                        """)
                .param("id", id)
                .param("ticket", ticketId)
                .param("message", messageId)
                .param("kind", kind)
                .param("now", now)
                .param("forced", forced)
                .update();
        events.publishEvent(new Queued(id));
        return id;
    }

    /**
     * Owes the "we've got it" email, unless its address has had one in the last hour, or people who aren't signed in have
     * had the day's share: anyone can type anyone's address into the form. Says whether one is coming.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean acknowledge(UUID ticketId, @Nullable UUID userId, String address) {
        var lower = address.strip().toLowerCase(Locale.ROOT);
        // Two messages at once from one address are counted one after the other.
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('support-received:' || :address, 0))")
                .param("address", lower)
                .query((rs, n) -> 0)
                .list();
        long lately = jdbc.sql("""
                        select count(*) from support.emails e join support.tickets t on t.id = e.ticket_id
                        where e.kind = 'received' and e.created_at > :since and lower(t.reply_to) = :address
                        """)
                .param("since", Timestamp.from(now().minus(Duration.ofHours(1))))
                .param("address", lower)
                .query(Long.class)
                .single();
        if (lately > 0) {
            return false;
        }
        if (userId == null) {
            long today = jdbc.sql("""
                            select count(*) from support.emails e join support.tickets t on t.id = e.ticket_id
                            where e.kind = 'received' and e.created_at >= :since and t.user_id is null
                            """)
                    .param(
                            "since",
                            Timestamp.from(now().atZone(ZoneOffset.UTC)
                                    .truncatedTo(ChronoUnit.DAYS)
                                    .toInstant()))
                    .query(Long.class)
                    .single();
            if (today >= acknowledgementsSignedOut) {
                return false;
            }
        }
        queue(ticketId, null, RECEIVED);
        return true;
    }

    @Async(AsyncConfiguration.NOTICES)
    @TransactionalEventListener
    void on(Queued event) {
        send(event.emailId());
    }

    /** What a sending that didn't happen, or was refused, left: everything due, oldest first. */
    @Scheduled(fixedDelayString = "${support.email-every}")
    void sendDue() {
        oneAtATime.run("support:email", () -> {
            var due = jdbc.sql("""
                            select id from support.emails
                            where state = 'queued' and next_attempt_at <= :now
                              and (claimed_until is null or claimed_until <= :now)
                            order by next_attempt_at
                            limit :limit
                            """)
                    .param("now", Timestamp.from(now()))
                    .param("limit", AT_ONCE)
                    .query(UUID.class)
                    .list();
            due.forEach(this::send);
            jobs.succeeded(JOB);
        });
    }

    /** Sends one, if it's due and nobody else is sending it, and records what became of it. */
    void send(UUID emailId) {
        var now = now();
        var claimed = jdbc.sql("""
                        update support.emails set claimed_until = :until
                        where id = :id and state = 'queued' and next_attempt_at <= :now
                          and (claimed_until is null or claimed_until <= :now)
                        returning *
                        """)
                .param("until", Timestamp.from(now.plus(CLAIM)))
                .param("now", Timestamp.from(now))
                .param("id", emailId)
                .query(SupportOutbox::email)
                .optional();
        if (claimed.isEmpty()) {
            return;
        }
        var email = claimed.get();
        var letter = letter(email);
        if (letter.isEmpty()) {
            fail(email, "no-address");
            return;
        }
        try {
            emails.send(letter.get());
        } catch (EmailNotSent notSent) {
            switch (notSent.why()) {
                case HELD -> later(email, email.attempts(), notSent.notBefore(), "daily-limit");
                case BOUNCED -> fail(email, "bounced");
                case REFUSED -> {
                    var attempts = email.attempts() + 1;
                    if (attempts >= MOST_ATTEMPTS) {
                        fail(email, "refused");
                    } else {
                        var wait = Duration.ofMinutes(1L << (attempts - 1));
                        later(
                                email,
                                attempts,
                                now().plus(wait.compareTo(LONGEST_WAIT) > 0 ? LONGEST_WAIT : wait),
                                "refused");
                    }
                }
            }
            return;
        }
        jdbc.sql("""
                        update support.emails
                        set state = 'sent', sent_at = :now, claimed_until = null, failure = null
                        where id = :id and state = 'queued'
                        """)
                .param("now", Timestamp.from(now()))
                .param("id", email.id())
                .update();
        registry.counter("support.emails", "outcome", "sent").increment();
    }

    private void later(Email email, int attempts, @Nullable Instant at, String why) {
        jdbc.sql("""
                        update support.emails
                        set attempts = :attempts, next_attempt_at = :at, claimed_until = null, failure = :why
                        where id = :id
                        """)
                .param("attempts", attempts)
                .param("at", Timestamp.from(at == null ? now().plus(LONGEST_WAIT) : at))
                .param("why", why)
                .param("id", email.id())
                .update();
        registry.counter("support.emails", "outcome", why.equals("daily-limit") ? "held" : "retried")
                .increment();
    }

    /** Given up on, or bounced: said beside the message, and an answer that didn't arrive puts its ticket back to do. */
    private void fail(Email email, String why) {
        transactions.executeWithoutResult(status -> {
            var changed = jdbc.sql("""
                            update support.emails
                            set state = 'failed', failed_at = :now, claimed_until = null, failure = :why
                            where id = :id and state <> 'failed'
                            """)
                    .param("now", Timestamp.from(now()))
                    .param("why", why)
                    .param("id", email.id())
                    .update();
            if (changed == 1 && email.kind().equals(ANSWER)) {
                jdbc.sql("""
                                update support.tickets set status = 'open', resolved_at = null, updated_at = :now
                                where id = :id and status <> 'open'
                                """)
                        .param("now", Timestamp.from(now()))
                        .param("id", email.ticketId())
                        .update();
            }
        });
        registry.counter("support.emails", "outcome", "failed").increment();
        log.warn("Support email {} of ticket {} not delivered: {}", email.id(), email.ticketId(), why);
    }

    /** The provider's bounce: the email it was about, by its Message-ID, or the ticket's number in its subject. */
    @EventListener
    void on(EmailBounced bounced) {
        var byId = OUR_ID.matcher(bounced.messageId())
                .results()
                .map(match -> match.group(1))
                .findFirst()
                .flatMap(SupportOutbox::uuid)
                .flatMap(this::find);
        byId.or(() -> {
                    var number = NUMBER.matcher(bounced.subject());
                    if (!number.find()) {
                        return Optional.empty();
                    }
                    return jdbc.sql("""
                                    select e.* from support.emails e join support.tickets t on t.id = e.ticket_id
                                    where t.number = :number and e.state = 'sent'
                                    order by e.sent_at desc limit 1
                                    """)
                            .param("number", Long.parseLong(number.group(1)))
                            .query(SupportOutbox::email)
                            .optional();
                })
                .ifPresent(email -> fail(email, "bounced"));
    }

    private static Optional<UUID> uuid(String text) {
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException notOne) {
            return Optional.empty();
        }
    }

    Optional<Email> find(UUID id) {
        return jdbc.sql("select * from support.emails where id = :id")
                .param("id", id)
                .query(SupportOutbox::email)
                .optional();
    }

    /** A ticket's emails, oldest first. */
    List<Email> of(UUID ticketId) {
        return jdbc.sql("select * from support.emails where ticket_id = :ticket order by created_at, id")
                .param("ticket", ticketId)
                .query(SupportOutbox::email)
                .list();
    }

    /**
     * Sends one that didn't arrive again, as a new email with its own Message-ID (the provider would take a repeat of
     * the old one for the same email and send nothing), whatever the address did before.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    UUID again(Email failed) {
        return insert(failed.ticketId(), failed.messageId(), failed.kind(), true);
    }

    /** What a row says, composed now from its ticket: nothing for one whose ticket has no address any more. */
    private Optional<Letter> letter(Email email) {
        return jdbc.sql("select * from support.tickets where id = :id")
                .param("id", email.ticketId())
                .query(Tickets::ticket)
                .optional()
                .filter(ticket -> ticket.replyTo() != null && !ticket.replyTo().isBlank())
                .flatMap(ticket -> compose(email, ticket));
    }

    private Optional<Letter> compose(Email email, Tickets.StoredTicket ticket) {
        var reader = ticket.userId() == null ? AccountProfile.INDIA : profiles.of(ticket.userId());
        var link = ticket.userId() == null ? "/" : "/account/help/ticket/?id=" + ticket.id();
        var whoToAsk = Tickets.DUE.contains(ticket.topic()) ? "\n\n" + legal.whoToAsk() : "";
        var title = "Re: your message (#" + ticket.number() + ")";
        String body;
        if (email.kind().equals(RECEIVED)) {
            title = "We've got your message (#" + ticket.number() + ")";
            body = "Thank you. A person reads every message"
                    + (ticket.dueAt() == null
                            ? ""
                            : ", and we answer this kind within " + Tickets.due(legal) + " at the latest")
                    + ". We'll email you here. Reply here, not by email: our address takes no replies."
                    + (ticket.userId() == null
                            ? " To add something, send another message from the Contact page and give the number #"
                                    + ticket.number() + "."
                            : " To add something, open the link.")
                    + whoToAsk;
        } else {
            var answer = jdbc.sql("select body from support.messages where id = :id")
                    .param("id", email.messageId())
                    .query(String.class)
                    .optional();
            if (answer.isEmpty()) {
                return Optional.empty();
            }
            body = answer.get() + "\n\nReply here, not by email: our address takes no replies. "
                    + (ticket.userId() == null
                            ? "To answer, send a message from the Contact page and give the number #" + ticket.number()
                                    + "."
                            : "Open the link to answer.")
                    + whoToAsk;
        }
        var priority = email.kind().equals(RECEIVED)
                ? EmailPriority.CAN_WAIT
                : Tickets.DUE.contains(ticket.topic()) ? EmailPriority.ESSENTIAL : EmailPriority.ORDINARY;
        return Optional.of(new Letter(
                ticket.replyTo(),
                reader,
                email.id(),
                title,
                body,
                link,
                priority,
                null,
                email.kind().equals(RECEIVED),
                null,
                email.forced()));
    }

    private double oldestWaiting() {
        var oldest = jdbc.sql("""
                        select min(next_attempt_at) from support.emails
                        where state = 'queued' and next_attempt_at <= :now and coalesce(failure, '') <> 'daily-limit'
                        """)
                .param("now", Timestamp.from(now()))
                .query((rs, n) -> Optional.ofNullable(rs.getTimestamp(1)))
                .single();
        return oldest.map(at -> (double) Duration.between(at.toInstant(), now()).toSeconds())
                .orElse(0d);
    }

    private static Email email(ResultSet rs, int row) throws SQLException {
        return new Email(
                rs.getObject("id", UUID.class),
                rs.getObject("ticket_id", UUID.class),
                rs.getObject("message_id", UUID.class),
                rs.getString("kind"),
                rs.getString("state"),
                rs.getInt("attempts"),
                rs.getTimestamp("next_attempt_at").toInstant(),
                rs.getTimestamp("created_at").toInstant(),
                instant(rs.getTimestamp("sent_at")),
                instant(rs.getTimestamp("failed_at")),
                rs.getString("failure"),
                rs.getBoolean("forced"));
    }

    private static @Nullable Instant instant(@Nullable Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
