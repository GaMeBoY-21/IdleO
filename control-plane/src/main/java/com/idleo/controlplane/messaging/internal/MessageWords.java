package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.ContactHandles;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What words may be written, on a send and on an edit alike (ADR 0078, ADR 0082): their length, no contact details or
 * way to pay, and no phone number split over one person's messages of the last few minutes.
 */
@Component
class MessageWords {

    /** The longest message, in characters as people count them (code points, not UTF-16 units). */
    static final int LONGEST = 2000;

    /** How far either side of a message its writer's other words are read for a number split between them. */
    static final Duration SPLIT_WITHIN = Duration.ofMinutes(10);

    private final JdbcClient jdbc;
    private final MessageSeal seal;

    MessageWords(JdbcClient jdbc, MessageSeal seal) {
        this.jdbc = jdbc;
        this.seal = seal;
    }

    /** The words as they'd be kept: trimmed, not empty, not too long, and holding no contact details by themselves. */
    String clean(String typed) {
        var body = typed.strip();
        if (body.isEmpty()) {
            throw ApiProblem.invalid("body", "Write something to send.");
        }
        if (body.codePointCount(0, body.length()) > LONGEST) {
            throw ApiProblem.invalid("body", "A message is at most " + LONGEST + " characters.");
        }
        ContactHandles.locate(body).ifPresent(found -> refuse(body, found));
        return body;
    }

    /** One of a writer's messages: the words it shows now, and the words it first showed. */
    private record Said(UUID id, String now, String first) {}

    /**
     * Refuses words that finish a phone number begun in the writer's other messages here, as they read now or as they
     * were first sent (an edit or a delete doesn't unsay them). Called under the writer's lock.
     *
     * @param editing the message being edited, or null for a new one
     * @param at when that message was written, or now for a new one
     */
    void checkSplit(UUID threadId, UUID writer, String body, @Nullable UUID editing, Instant at) {
        var said = said(threadId, writer, at);
        var cut = editing == null ? null : editing;
        for (var original : List.of(false, true)) {
            var before = new ArrayList<String>();
            var after = new ArrayList<String>();
            for (var one : said) {
                if (one.id().equals(cut)) {
                    continue;
                }
                var words = original ? one.first() : one.now();
                (cut == null || one.id().compareTo(cut) < 0 ? before : after).add(words);
            }
            ContactHandles.phoneAcross(String.join(" ", before), body, String.join(" ", after))
                    .ifPresent(found -> refuse(body, found));
        }
    }

    private List<Said> said(UUID threadId, UUID writer, Instant at) {
        record Row(UUID id, @Nullable String words) {}
        var rows = jdbc.sql("""
                        select id, body, body_sealed from messaging.messages
                        where thread_id = :thread and sender_id = :writer and created_at between :from and :to
                          and (kind = 'text' or deleted_at is not null)
                        order by id desc limit 200""")
                .param("thread", threadId)
                .param("writer", writer)
                .param("from", Timestamp.from(at.minus(SPLIT_WITHIN)))
                .param("to", Timestamp.from(at.plus(SPLIT_WITHIN)))
                .query((rs, n) -> {
                    var id = rs.getObject("id", UUID.class);
                    var sealed = rs.getBytes("body_sealed");
                    var plain = rs.getString("body");
                    // A message deleted for both has no words of its own: its versions do.
                    return new Row(id, sealed == null && plain == null ? null : seal.open(threadId, id, sealed, plain));
                })
                .list()
                .reversed();
        if (rows.isEmpty()) {
            return List.of();
        }
        var versions = new LinkedHashMap<UUID, List<String>>();
        jdbc.sql("""
                        select id, message_id, body_sealed from messaging.message_versions
                        where message_id in (:messages) order by id""").param("messages", rows.stream().map(Row::id).toList()).query(rs -> {
            var message = rs.getObject("message_id", UUID.class);
            versions.computeIfAbsent(message, none -> new ArrayList<>())
                    .add(seal.openVersion(
                            threadId, message, rs.getObject("id", UUID.class), rs.getBytes("body_sealed")));
        });
        var said = new ArrayList<Said>();
        for (var row : rows) {
            var earlier = versions.getOrDefault(row.id(), List.of());
            var now = row.words() != null ? row.words() : earlier.isEmpty() ? "" : earlier.getLast();
            said.add(new Said(row.id(), now, earlier.isEmpty() ? now : earlier.getFirst()));
        }
        return said;
    }

    /** The refusal, naming the part to take out so an honest person can fix it. */
    private static void refuse(String body, ContactHandles.Found found) {
        var what = switch (found.kind()) {
            case PHONE -> "phone number";
            case EMAIL -> "email address";
            case UPI -> "UPI ID";
            case PAYMENT -> "payment details";
            case MESSAGING_APP -> "other messaging app";
        };
        throw ApiProblem.of(
                Problem.MESSAGE_HOLDS_CONTACT_DETAILS,
                "Contact details and payments stay on IdleO. Take out the " + what + " and send it again.",
                Map.of(
                        "kind",
                        found.kind().name().toLowerCase(Locale.ROOT),
                        "part",
                        body.substring(found.start(), found.end())));
    }
}
