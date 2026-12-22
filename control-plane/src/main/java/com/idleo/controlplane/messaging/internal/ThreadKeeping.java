package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * How one side keeps a conversation (ADR 0082): pinned, muted, archived, marked unread, and searched. All of it is
 * theirs alone and never shown to the other side.
 */
@Component
class ThreadKeeping {

    static final int MOST_PINNED = 3;

    /** How long "always" is. */
    static final Instant ALWAYS = Instant.parse("9999-01-01T00:00:00Z");

    /** The most messages one search request reads, and the most it answers with. */
    static final int SEARCHED_AT_ONCE = 600;

    static final int MOST_FOUND = 20;
    private static final int PAGE = 200;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final Conversations conversations;

    ThreadKeeping(JdbcClient jdbc, Clock clock, TransactionTemplate transactions, Conversations conversations) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.transactions = transactions;
        this.conversations = conversations;
    }

    /**
     * Changes what's given and leaves the rest.
     *
     * @param mute {@code off}, {@code 8h}, {@code week} or {@code always}
     */
    void keep(
            Conversations.Mine mine,
            @Nullable Boolean pinned,
            @Nullable String mute,
            @Nullable Boolean archived,
            @Nullable Boolean unread) {
        var now = clock.instant();
        transactions.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into messaging.thread_settings (thread_id, side, updated_at)
                            values (:thread, :side, :now)
                            on conflict (thread_id, side) do update set updated_at = excluded.updated_at""")
                    .param("thread", mine.id())
                    .param("side", mine.me().value())
                    .param("now", Timestamp.from(now))
                    .update();
            if (mute != null) {
                var until = switch (mute) {
                    case "off" -> null;
                    case "8h" -> now.plus(Duration.ofHours(8));
                    case "week" -> now.plus(Duration.ofDays(7));
                    case "always" -> ALWAYS;
                    default -> throw ApiProblem.invalid("mute", "Mute for 8h, a week or always, or off.");
                };
                set(mine, "muted_until", until);
            }
            if (archived != null) {
                set(mine, "archived_at", archived ? now : null);
                if (archived) {
                    set(mine, "pinned_at", null);
                }
            }
            if (pinned != null) {
                if (pinned) {
                    requireRoomToPin(mine);
                    set(mine, "archived_at", null);
                }
                set(mine, "pinned_at", pinned ? now : null);
            }
            if (unread != null) {
                set(mine, "marked_unread_at", unread ? now : null);
            }
        });
    }

    /** One of the four times on this side's row; {@code column} is one of this class's own. */
    private void set(Conversations.Mine mine, String column, @Nullable Instant at) {
        jdbc.sql("update messaging.thread_settings set " + column + " = :at where thread_id = :thread and side = :side")
                .param("at", at == null ? null : Timestamp.from(at), java.sql.Types.TIMESTAMP)
                .param("thread", mine.id())
                .param("side", mine.me().value())
                .update();
    }

    private void requireRoomToPin(Conversations.Mine mine) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "messages:pins:" + mine.account())
                .query()
                .listOfRows();
        var others = jdbc.sql("""
                        select count(*) from messaging.thread_settings k
                        join messaging.threads t on t.id = k.thread_id
                        where k.pinned_at is not null and t.id <> :thread
                          and ((t.renter_id = :user and k.side = 'renter') or (t.host_id = :user and k.side = 'host'))""")
                .param("thread", mine.id())
                .param("user", mine.account())
                .query(Integer.class)
                .single();
        if (others >= MOST_PINNED) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "You can pin up to 3 conversations. Unpin one first.");
        }
    }

    /**
     * @param matches newest first
     * @param next where to search on from, when there's more to read
     */
    record Found(List<Conversations.Line> matches, @Nullable UUID next) {}

    /**
     * Looks for {@code words} in what this side can see of the thread, newest first. The words are sealed at rest, so
     * SQL can't search them and mustn't: the server opens a bounded run of the caller's own thread and matches in
     * memory. There is no index, and what was searched for is kept nowhere.
     */
    Found search(Conversations.Mine mine, String words, @Nullable UUID before) {
        var wanted = words.strip().toLowerCase(Locale.ROOT);
        if (wanted.isEmpty()) {
            throw ApiProblem.invalid("q", "Write something to look for.");
        }
        var matches = new ArrayList<Conversations.Line>();
        var from = before;
        for (var read = 0; read < SEARCHED_AT_ONCE; read += PAGE) {
            var page = conversations.messages(mine.id(), from, PAGE, mine.me());
            for (var line : page) {
                from = line.id();
                if (line.kind().equals("text")
                        && line.body().toLowerCase(Locale.ROOT).contains(wanted)) {
                    matches.add(line);
                    if (matches.size() == MOST_FOUND) {
                        return new Found(matches, from);
                    }
                }
            }
            if (page.size() < PAGE) {
                return new Found(matches, null);
            }
        }
        return new Found(matches, from);
    }
}
