package com.idleo.controlplane.support.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.AdminSearch;
import com.idleo.controlplane.AdminSubject;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The console's search over tickets (ADR 0052): by number, with or without its #, or by id. */
@Configuration(proxyBeanMethods = false)
class SupportSearch {

    private static final String NUMBER = "#?[0-9]{1,18}";

    @Bean
    AdminSearch ticketsAdminSearch(JdbcClient jdbc) {
        return search(jdbc, "ticket", AdminPermission.TICKETS_READ, "topic <> 'security'");
    }

    /** Security reports are found only by those who may read them (ADR 0106). */
    @Bean
    AdminSearch securityReportsAdminSearch(JdbcClient jdbc) {
        return search(jdbc, "securityReport", AdminPermission.TICKETS_SECURITY, "topic = 'security'");
    }

    /** What a ticket's notes are on: the person who sent it, when they have an account. */
    @Bean
    AdminSubject ticketSubject(JdbcClient jdbc, Tickets tickets) {
        return new AdminSubject() {
            @Override
            public String kind() {
                return "ticket";
            }

            @Override
            public Optional<UUID> person(UUID id) {
                return tickets.find(id).map(Tickets.StoredTicket::userId);
            }

            @Override
            public boolean exists(UUID id) {
                return tickets.find(id).isPresent();
            }

            @Override
            public boolean visibleTo(UUID id, UUID admin) {
                return tickets.find(id)
                        .map(ticket -> !ticket.topic().equals("security") || tickets.seesSecurity(admin))
                        .orElse(true);
            }
        };
    }

    private static AdminSearch search(JdbcClient jdbc, String type, AdminPermission permission, String which) {
        return AdminSearch.of(type, permission, (query, limit) -> {
            var id = query.id();
            if (id.isEmpty() && !query.text().matches(NUMBER)) {
                return List.of();
            }
            var sql = "select id, number, topic, status from support.tickets where " + which + " and ";
            var statement = id.isPresent()
                    ? jdbc.sql(sql + "id = :id").param("id", id.get())
                    : jdbc.sql(sql + "number = :number")
                            .param("number", Long.parseLong(query.text().replace("#", "")));
            return statement
                    .query((rs, n) -> new AdminSearch.SearchHit(
                            "ticket",
                            rs.getObject("id").toString(),
                            "#" + rs.getLong("number"),
                            rs.getString("topic") + " · " + rs.getString("status")))
                    .list();
        });
    }
}
