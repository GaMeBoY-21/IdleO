package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.ExportRows;
import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.PersonalData;
import com.idleo.controlplane.RetentionRule;
import com.idleo.controlplane.support.TicketsErased;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What support holds about a person (ADR 0037, docs/reference/personal-data-map.md): their messages and our answers. Erasure
 * empties every ticket's address and words; resolved tickets are deleted after {@code legal.retention.support-tickets}.
 */
@Configuration(proxyBeanMethods = false)
class SupportPersonalData implements PersonalData {

    private final JdbcClient jdbc;
    private final ExportRows rows;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;

    SupportPersonalData(
            JdbcClient jdbc, ExportRows rows, TransactionTemplate transactions, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.rows = rows;
        this.transactions = transactions;
        this.events = events;
    }

    @Override
    public String module() {
        return "support";
    }

    @Override
    public List<Group> summary(UUID userId) {
        return List.of(jdbc.sql("select count(*), min(created_at), max(created_at) from support.tickets"
                        + " where user_id = :user")
                .param("user", userId)
                .query((rs, n) -> new Group(
                        "messages",
                        "messages to support",
                        rs.getLong(1),
                        rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant(),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant()))
                .single());
    }

    @Override
    public List<Part> export(UUID userId) {
        var tickets = rows.list(jdbc, """
                select id, number, topic, status, reply_to, subject, name, organisation, session_id, host_id,
                       created_at, due_at, resolved_at
                from support.tickets where user_id = :user order by created_at
                """, Map.of("user", userId));
        for (var ticket : tickets) {
            ticket.put(
                    "messages",
                    rows.list(
                            jdbc,
                            "select author, body, created_at from support.messages where ticket_id = :ticket"
                                    + " order by created_at, id",
                            Map.of("ticket", UUID.fromString((String) ticket.get("id")))));
            ticket.put(
                    "attachments",
                    rows.list(
                            jdbc,
                            "select name, content_type, size_bytes, created_at from support.attachments"
                                    + " where ticket_id = :ticket order by created_at, id",
                            Map.of("ticket", UUID.fromString((String) ticket.get("id")))));
            ticket.put(
                    "bugReport",
                    rows.list(
                            jdbc,
                            "select title, stops, expected, steps, page, site, app_version, browser, system,"
                                    + " window_size, language, error_type, trace_id, state, fixed_in"
                                    + " from support.bugs where ticket_id = :ticket",
                            Map.of("ticket", UUID.fromString((String) ticket.get("id")))));
        }
        return List.of(new Part("messages", "supportTickets", tickets));
    }

    @Override
    @Transactional
    public void erase(UUID userId, ErasureStep step) {
        if (step != ErasureStep.DELETE_RECORDS) {
            return;
        }
        jdbc.sql("""
                        update support.messages set body = ''
                        where body <> '' and ticket_id in (select id from support.tickets where user_id = :user)
                        """).param("user", userId).update();
        // Their files leave storage with their rows (the dead_objects trigger).
        jdbc.sql("""
                        delete from support.attachments
                        where ticket_id in (select id from support.tickets where user_id = :user)
                        """).param("user", userId).update();
        jdbc.sql("""
                        update support.bugs
                        set title = '', expected = null, steps = null, page = null, app_version = null, browser = null,
                            system = null, window_size = null, language = null, trace_id = null
                        where ticket_id in (select id from support.tickets where user_id = :user)
                        """).param("user", userId).update();
        jdbc.sql("""
                        update support.tickets set reply_to = null, subject = null, name = null, organisation = null
                        where user_id = :user
                          and (reply_to is not null or subject is not null or name is not null
                               or organisation is not null)
                        """).param("user", userId).update();
        jdbc.sql("delete from support.idempotency_keys where user_id = :user")
                .param("user", userId)
                .update();
    }

    /** Resolved tickets, with their messages, after {@code legal.retention.support-tickets}. */
    @Bean
    RetentionRule supportTicketsRule(LegalSettings legal) {
        return RetentionRule.of(
                "support-tickets",
                now -> transactions.execute(status -> {
                    var gone = jdbc.sql(
                                    "delete from support.tickets where status = 'resolved' and resolved_at < :before"
                                            + " returning id")
                            .param(
                                    "before",
                                    Timestamp.from(now.minus(legal.retention().supportTickets())))
                            .query(UUID.class)
                            .list();
                    events.publishEvent(new TicketsErased(gone));
                    return gone.size();
                }));
    }
}
