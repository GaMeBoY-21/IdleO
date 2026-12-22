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
 * What messaging holds about a person (ADR 0037, ADR 0078, ADR 0082, docs/reference/personal-data-map.md): their
 * threads with the people they rented from or hosted for, what they wrote and reacted there, how far they've received
 * and read, how they keep each conversation and their two message settings. The export holds their own messages (with
 * earlier versions and words they deleted, while those are kept) and the threads' sessions, never what the other side
 * wrote: that is the other person's. Erasure empties every message they wrote (the other side sees that one was there,
 * not a word of it) and their kept versions, deletes their reactions, settings and hidden-for-me marks, forgets when
 * they saw anything, takes their name off their reports, and deletes any restriction and their kept answers; the other
 * side keeps what they wrote themselves.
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
            var own = Map.<String, Object>of("thread", id, "side", thread.get("side"));
            thread.put(
                    "reactions",
                    rows.list(
                            jdbc,
                            "select message_id, emoji, reacted_at from messaging.reactions"
                                    + " where thread_id = :thread and side = :side order by reacted_at",
                            own));
            thread.put(
                    "receivedUpTo",
                    rows.list(
                            jdbc,
                            "select last_delivered, delivered_at from messaging.delivered_positions"
                                    + " where thread_id = :thread and side = :side",
                            own));
            thread.put(
                    "readUpTo",
                    rows.list(
                            jdbc,
                            "select last_read, read_at from messaging.read_positions"
                                    + " where thread_id = :thread and side = :side",
                            own));
            thread.put(
                    "seen",
                    rows.list(
                            jdbc,
                            "select up_to_id, seen_at from messaging.seen_marks"
                                    + " where thread_id = :thread and side = :side order by up_to_id",
                            own));
            thread.put(
                    "settings",
                    rows.list(
                            jdbc,
                            "select pinned_at, muted_until, archived_at, marked_unread_at from messaging.thread_settings"
                                    + " where thread_id = :thread and side = :side",
                            own));
            thread.put(
                    "deletedForMe",
                    rows.list(
                            jdbc,
                            "select message_id, removed_at from messaging.removals"
                                    + " where thread_id = :thread and side = :side order by removed_at",
                            own));
            thread.put("earlierWords", earlierWords(id, userId));
            var sent = rows.list(
                    jdbc,
                    "select id, kind, session_id, reply_to, created_at, edited_at, deleted_at, hidden_at"
                            + " from messaging.messages"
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
        var settings = rows.list(
                jdbc,
                "select seen_ticks, show_online, updated_at from messaging.preferences where user_id = :user",
                Map.of("user", userId));
        return List.of(
                new Part("messages", "messageThreads", threads),
                new Part("reports", "messageReports", reports),
                new Part("messages", "messageSettings", settings));
    }

    /** What their messages said before they edited or deleted them, while it's kept. */
    private List<Map<String, Object>> earlierWords(UUID threadId, UUID userId) {
        var versions = rows.list(
                jdbc,
                "select id, message_id, why, replaced_at from messaging.message_versions"
                        + " where thread_id = :thread and sender_id = :user order by replaced_at, id",
                Map.of("thread", threadId, "user", userId));
        var words = new HashMap<String, String>();
        jdbc.sql("select id, message_id, body_sealed from messaging.message_versions"
                        + " where thread_id = :thread and sender_id = :user")
                .param("thread", threadId)
                .param("user", userId)
                .query((rs, n) -> {
                    var version = rs.getObject("id", UUID.class);
                    return words.put(
                            version.toString(),
                            seal.openVersion(
                                    threadId,
                                    rs.getObject("message_id", UUID.class),
                                    version,
                                    rs.getBytes("body_sealed")));
                })
                .list();
        versions.forEach(line -> line.put("body", words.getOrDefault((String) line.get("id"), "")));
        return versions;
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
        jdbc.sql("delete from messaging.message_versions where sender_id = :user")
                .param("user", userId)
                .update();
        jdbc.sql("delete from messaging.reactions where user_id = :user")
                .param("user", userId)
                .update();
        jdbc.sql("delete from messaging.preferences where user_id = :user")
                .param("user", userId)
                .update();
        // Their side of each thread: how they kept it, what they hid from themselves, and when they saw anything.
        for (var table : List.of("thread_settings", "removals")) {
            jdbc.sql("delete from messaging." + table + " k using messaging.threads t where t.id = k.thread_id"
                            + " and ((t.renter_id = :user and k.side = 'renter')"
                            + " or (t.host_id = :user and k.side = 'host'))")
                    .param("user", userId)
                    .update();
        }
        jdbc.sql("""
                        update messaging.seen_marks k set seen_at = null from messaging.threads t
                        where t.id = k.thread_id and k.seen_at is not null
                          and ((t.renter_id = :user and k.side = 'renter')
                               or (t.host_id = :user and k.side = 'host'))""").param("user", userId).update();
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
