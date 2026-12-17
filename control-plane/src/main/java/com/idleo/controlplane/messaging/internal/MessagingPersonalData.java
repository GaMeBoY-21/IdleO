package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ExportRows;
import com.idleo.controlplane.PersonalData;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * What messaging holds about a person (ADR 0037, ADR 0078, docs/reference/personal-data-map.md): their threads with the
 * people they rented from or hosted for, and what they wrote there. The export holds their own messages and the
 * threads' sessions, never what the other side wrote: that is the other person's. Erasure empties every message they
 * wrote (the other side sees that one was there, not a word of it), takes their name off their reports, and deletes any
 * restriction and their kept answers; the other side keeps what they wrote themselves.
 */
@Component
class MessagingPersonalData implements PersonalData {

    private final JdbcClient jdbc;
    private final ExportRows rows;
    private final MessageSeal seal;

    MessagingPersonalData(JdbcClient jdbc, ExportRows rows, MessageSeal seal) {
        this.jdbc = jdbc;
        this.rows = rows;
        this.seal = seal;
    }

    @Override
    public String module() {
        return "messaging";
    }

    @Override
    public List<Group> summary(UUID userId) {
        return List.of(jdbc.sql("select count(*), min(created_at), max(created_at) from messaging.messages"
                        + " where sender_id = :user and kind = 'text'")
                .param("user", userId)
                .query((rs, n) -> new Group(
                        "messages",
                        "messages to renters and hosts",
                        rs.getLong(1),
                        rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant(),
                        rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant()))
                .single());
    }

    @Override
    public List<Part> export(UUID userId) {
        var threads = rows.list(jdbc, """
                select id, case when renter_id = :user then 'renter' else 'host' end as side, opened_at, active_at
                from messaging.threads where renter_id = :user or host_id = :user order by opened_at
                """, Map.of("user", userId));
        for (var thread : threads) {
            var id = UUID.fromString((String) thread.get("id"));
            thread.put(
                    "sessions",
                    rows.list(
                            jdbc,
                            "select session_id, gpu, started_at from messaging.thread_sessions where thread_id = :thread"
                                    + " order by started_at",
                            Map.of("thread", id)));
            var sent = rows.list(
                    jdbc,
                    "select id, kind, session_id, created_at, hidden_at from messaging.messages"
                            + " where thread_id = :thread and sender_id = :user order by id",
                    Map.of("thread", id, "user", userId));
            // Their words, opened here in the server (ADR 0079): the export is theirs to read.
            var words = new HashMap<String, String>();
            jdbc.sql(
                            "select id, body, body_sealed from messaging.messages where thread_id = :thread and sender_id = :user")
                    .param("thread", id)
                    .param("user", userId)
                    .query((rs, n) -> {
                        var message = rs.getObject("id", UUID.class);
                        return words.put(
                                message.toString(),
                                seal.open(id, message, rs.getBytes("body_sealed"), rs.getString("body")));
                    })
                    .list();
            sent.forEach(line -> line.put("body", words.getOrDefault((String) line.get("id"), "")));
            thread.put("sent", sent);
        }
        var reports = rows.list(jdbc, """
                select id, thread_id, message_id, reason, details, created_at, state, outcome
                from messaging.reports where reporter_id = :user order by created_at
                """, Map.of("user", userId));
        return List.of(new Part("messages", "messageThreads", threads), new Part("reports", "messageReports", reports));
    }

    @Override
    @Transactional
    public void erase(UUID userId, ErasureStep step) {
        if (step != ErasureStep.DELETE_RECORDS) {
            return;
        }
        // The other side keeps the line, so their history still makes sense, but not a word of it, nor an admin's
        // reason
        // for hiding it, which may quote it (a hidden line stays hidden, with a reason that says nothing).
        jdbc.sql("""
                        update messaging.messages set kind = 'erased', body = '', body_sealed = null, session_id = null,
                            sender_id = null, hidden_reason = case when hidden_at is null then null else '' end
                        where sender_id = :user""").param("user", userId).update();
        jdbc.sql("update messaging.reports set reporter_id = null, details = null where reporter_id = :user")
                .param("user", userId)
                .update();
        jdbc.sql("delete from messaging.restrictions where user_id = :user")
                .param("user", userId)
                .update();
        jdbc.sql("delete from messaging.idempotency_keys where user_id = :user")
                .param("user", userId)
                .update();
    }
}
