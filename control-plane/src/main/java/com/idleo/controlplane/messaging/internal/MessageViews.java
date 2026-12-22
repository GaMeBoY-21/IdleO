package com.idleo.controlplane.messaging.internal;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Messages as one side of a thread is shown them: each with its quote read now (so a hidden, deleted or erased original
 * says so in every quote), its reactions, and on the side's own the tick.
 */
@Component
class MessageViews {

    private final JdbcClient jdbc;
    private final MessageSeal seal;
    private final Receipts receipts;

    MessageViews(JdbcClient jdbc, MessageSeal seal, Receipts receipts) {
        this.jdbc = jdbc;
        this.seal = seal;
        this.receipts = receipts;
    }

    List<MessagesController.ThreadMessage> of(Conversations.Mine mine, List<Conversations.Line> lines) {
        if (lines.isEmpty()) {
            return List.of();
        }
        var quotes = quotes(mine, lines);
        var reactions = reactions(mine, lines);
        var theirs = receipts.theirs(
                mine,
                lines.stream().map(Conversations.Line::id).min(UUID::compareTo).orElseThrow());
        return lines.stream()
                .map(line -> {
                    var own = line.sender() == mine.me() && line.kind().equals("text");
                    var deleted = line.deletedAt() != null;
                    return new MessagesController.ThreadMessage(
                            line.id(),
                            line.sender() == mine.me(),
                            line.kind(),
                            line.body(),
                            line.sessionId(),
                            line.createdAt(),
                            line.editedAt(),
                            deleted,
                            line.replyTo() == null ? null : quotes.get(line.replyTo()),
                            deleted ? List.of() : reactions.getOrDefault(line.id(), List.of()),
                            own ? theirs.state(line.id()) : null,
                            own ? theirs.seenAt(line.id()) : null);
                })
                .toList();
    }

    private Map<UUID, MessagesController.QuotedMessage> quotes(
            Conversations.Mine mine, List<Conversations.Line> lines) {
        var wanted = lines.stream()
                .map(Conversations.Line::replyTo)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        var found = new HashMap<UUID, MessagesController.QuotedMessage>();
        if (wanted.isEmpty()) {
            return found;
        }
        jdbc.sql("""
                        select m.id, m.sender, m.body, m.body_sealed,
                               m.kind = 'text' and m.hidden_at is null and not exists (
                                   select 1 from messaging.removals g where g.message_id = m.id and g.side = :side)
                                   as shown
                        from messaging.messages m where m.thread_id = :thread and m.id in (:ids)""")
                .param("side", mine.me().value())
                .param("thread", mine.id())
                .param("ids", wanted)
                .query(rs -> {
                    var id = rs.getObject("id", UUID.class);
                    found.put(
                            id,
                            new MessagesController.QuotedMessage(
                                    id,
                                    Party.of(rs.getString("sender")) == mine.me(),
                                    rs.getBoolean("shown")
                                            ? seal.open(mine.id(), id, rs.getBytes("body_sealed"), rs.getString("body"))
                                            : null));
                });
        // One whose row is gone altogether quotes as deleted too.
        wanted.forEach(id -> found.putIfAbsent(id, new MessagesController.QuotedMessage(id, false, null)));
        return found;
    }

    private Map<UUID, List<MessagesController.MessageReaction>> reactions(
            Conversations.Mine mine, List<Conversations.Line> lines) {
        var found = new HashMap<UUID, List<MessagesController.MessageReaction>>();
        jdbc.sql("""
                        select message_id, side, emoji from messaging.reactions
                        where message_id in (:ids) order by reacted_at""")
                .param("ids", lines.stream().map(Conversations.Line::id).toList())
                .query(rs -> {
                    found.computeIfAbsent(rs.getObject("message_id", UUID.class), none -> new java.util.ArrayList<>())
                            .add(new MessagesController.MessageReaction(
                                    rs.getString("emoji"), Party.of(rs.getString("side")) == mine.me()));
                });
        return found;
    }
}
