package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.identity.AdminRecords;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The versions of what an admin changes in messaging (ADR 0051): a report, a message they hide, a restriction. */
@Component
class MessagingAdminRecords implements AdminRecords {

    private final JdbcClient jdbc;

    MessagingAdminRecords(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<String, Function<Map<String, String>, OptionalLong>> versions() {
        return Map.of(
                "message-report",
                AdminRecords.byId(jdbc, "id", "select version from messaging.reports where id = :id"),
                "message",
                AdminRecords.byId(jdbc, "messageId", "select version from messaging.messages where id = :id"),
                "message-restriction",
                AdminRecords.byId(jdbc, "userId", "select version from messaging.restrictions where user_id = :id"));
    }
}
