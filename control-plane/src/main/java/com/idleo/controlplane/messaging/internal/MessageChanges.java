package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What can be done to a message once it's there (ADR 0082): edit your own for a while, delete it for yourself at any
 * time or for both for a while, and react. Words that are replaced or deleted stay sealed for a report's view
 * ({@code message_versions}), so nothing can be sent, seen and unsent before it can be reported. None of these is
 * activity: the thread keeps its place and nothing becomes unread again.
 */
@Component
class MessageChanges {

    static final Duration EDIT_WITHIN = Duration.ofMinutes(15);
    static final Duration DELETE_WITHIN = Duration.ofHours(1);

    /** The reactions there are. */
    static final List<String> REACTIONS = List.of("👍", "❤️", "😂", "😮", "🙏", "✅");

    private final JdbcClient jdbc;
    private final Clock clock;
    private final IdGenerator ids;
    private final TransactionTemplate transactions;
    private final Conversations conversations;
    private final MessageWords words;
    private final MessageSeal seal;

    MessageChanges(
            JdbcClient jdbc,
            Clock clock,
            IdGenerator ids,
            TransactionTemplate transactions,
            Conversations conversations,
            MessageWords words,
            MessageSeal seal) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.ids = ids;
        this.transactions = transactions;
        this.conversations = conversations;
        this.words = words;
        this.seal = seal;
    }

    /** Changes the words of the writer's own message, checked exactly as a send is. The same words change nothing. */
    Conversations.Line edit(Conversations.Mine mine, UUID writer, UUID messageId, String typed) {
        conversations.requireMayWrite(mine, writer);
        var body = words.clean(typed);
        return transactions.execute(status -> {
            conversations.lock(writer);
            var line = own(mine, messageId);
            if (!line.kind().equals("text")) {
                throw refused("That message can't be edited.");
            }
            if (line.body().equals(body)) {
                return line;
            }
            var now = clock.instant();
            if (now.isAfter(line.createdAt().plus(EDIT_WITHIN))) {
                throw refused("A message can be edited for 15 minutes after it's sent.");
            }
            words.checkSplit(mine.id(), writer, body, messageId, line.createdAt());
            keep(mine.id(), messageId, writer, "edited", line.body());
            jdbc.sql(
                            "update messaging.messages set body_sealed = :sealed, body = null, edited_at = :now where id = :id")
                    .param("sealed", seal.seal(mine.id(), messageId, body))
                    .param("now", Timestamp.from(now))
                    .param("id", messageId)
                    .update();
            conversations.changedQuietly(mine.id());
            return conversations.message(mine, messageId).orElseThrow(MessageChanges::gone);
        });
    }

    /**
     * Deletes the writer's own message for both: the line stays as "Message deleted", and its words are kept sealed for
     * a report until the retention job empties them. Again changes nothing.
     */
    boolean deleteForBoth(Conversations.Mine mine, UUID writer, UUID messageId) {
        return transactions.execute(status -> {
            conversations.lock(writer);
            var line = own(mine, messageId);
            if (line.deletedAt() != null) {
                return false;
            }
            if (!line.kind().equals("text")) {
                throw refused("That message can't be deleted for both of you.");
            }
            var now = clock.instant();
            if (now.isAfter(line.createdAt().plus(DELETE_WITHIN))) {
                throw refused("A message can be deleted for both of you for an hour after it's sent.");
            }
            keep(mine.id(), messageId, writer, "deleted", line.body());
            jdbc.sql("""
                            update messaging.messages set kind = 'erased', body = null, body_sealed = null,
                                session_id = null, deleted_at = :now
                            where id = :id""")
                    .param("now", Timestamp.from(now))
                    .param("id", messageId)
                    .update();
            conversations.changedQuietly(mine.id());
            return true;
        });
    }

    /** Takes a message off this side only. */
    void deleteForMe(Conversations.Mine mine, UUID messageId) {
        var there = jdbc.sql("""
                        select exists (select 1 from messaging.messages
                                       where id = :id and thread_id = :thread and hidden_at is null)""")
                .param("id", messageId)
                .param("thread", mine.id())
                .query(Boolean.class)
                .single();
        if (!there) {
            throw gone();
        }
        jdbc.sql("""
                        insert into messaging.removals (message_id, side, thread_id, removed_at)
                        values (:id, :side, :thread, :now) on conflict do nothing""")
                .param("id", messageId)
                .param("side", mine.me().value())
                .param("thread", mine.id())
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    /**
     * Puts this side's one reaction on a message, or with null takes it off. No email and no unread count for them.
     *
     * @return whether anything changed
     */
    boolean react(Conversations.Mine mine, UUID user, UUID messageId, @Nullable String emoji) {
        if (emoji != null && !REACTIONS.contains(emoji)) {
            throw ApiProblem.invalid("emoji", "Pick one of " + String.join(" ", REACTIONS) + ".");
        }
        conversations.requireMayWrite(mine, user);
        var line = conversations.message(mine, messageId).orElseThrow(MessageChanges::gone);
        if (!line.kind().equals("text")) {
            throw refused("That message can't be reacted to.");
        }
        return transactions.execute(status -> {
            var changed = emoji == null
                    ? jdbc.sql("delete from messaging.reactions where message_id = :id and side = :side")
                            .param("id", messageId)
                            .param("side", mine.me().value())
                            .update()
                    : jdbc.sql("""
                                    insert into messaging.reactions
                                        (message_id, side, thread_id, user_id, emoji, reacted_at)
                                    values (:id, :side, :thread, :user, :emoji, :now)
                                    on conflict (message_id, side) do update
                                    set emoji = excluded.emoji, reacted_at = excluded.reacted_at
                                    where messaging.reactions.emoji <> excluded.emoji""")
                            .param("id", messageId)
                            .param("side", mine.me().value())
                            .param("thread", mine.id())
                            .param("user", user)
                            .param("emoji", emoji)
                            .param("now", Timestamp.from(clock.instant()))
                            .update();
            if (changed > 0) {
                conversations.changedQuietly(mine.id());
            }
            return changed > 0;
        });
    }

    /** The writer's own message, as they see it: a hidden one isn't there for them, so it can't be changed. */
    private Conversations.Line own(Conversations.Mine mine, UUID messageId) {
        return conversations
                .message(mine, messageId)
                .filter(line -> Objects.equals(line.sender(), mine.me()))
                .orElseThrow(MessageChanges::gone);
    }

    private void keep(UUID threadId, UUID messageId, UUID writer, String why, String body) {
        var version = ids.newId();
        jdbc.sql("""
                        insert into messaging.message_versions
                            (id, message_id, thread_id, sender_id, why, body_sealed, replaced_at)
                        values (:id, :message, :thread, :sender, :why, :sealed, :now)""")
                .param("id", version)
                .param("message", messageId)
                .param("thread", threadId)
                .param("sender", writer)
                .param("why", why)
                .param("sealed", seal.sealVersion(threadId, messageId, version, body))
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    private static ApiProblem refused(String detail) {
        return ApiProblem.of(Problem.ACTION_REFUSED, detail);
    }

    private static ApiProblem gone() {
        return ApiProblem.of(Problem.NOT_FOUND, "That message isn't there any more.");
    }
}
