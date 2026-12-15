package com.idleo.controlplane.messaging.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Seals the words of messages written before they were sealed (ADR 0079), and any the release before writes during a
 * canary (ADR 0046), a batch at a time: each row is sealed and its plain words emptied in one update that matches only
 * while it's still plain, so two replicas never seal one twice. A send's Idempotency-Key record the release before wrote
 * keeps only its message's id after it. Each run reports how many messages it left plain ({@code
 * messaging.sealing_progress}); the release that drops the plain column refuses to run until that's none
 * ({@code messaging.refuse_unless_every_message_is_sealed()}).
 */
@Component
class MessageSealing {

    static final int BATCH = 200;

    private record Plain(UUID id, UUID threadId, String body) {}

    private final JdbcClient jdbc;
    private final MessageSeal seal;
    private final Clock clock;

    MessageSealing(JdbcClient jdbc, MessageSeal seal, Clock clock) {
        this.jdbc = jdbc;
        this.seal = seal;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${messaging.seal-plain-every:5m}")
    void sealAll() {
        while (sealPlain(BATCH) == BATCH) {
            Thread.yield();
        }
        forgetWordsInAnswers();
        report();
    }

    /** A send's record from the release before held its whole answer: it keeps only the message's id. */
    void forgetWordsInAnswers() {
        jdbc.sql("""
                        update messaging.idempotency_keys set response_body = response_body::jsonb ->> 'id'
                        where state = 'completed' and response_location like '/v1/messages/threads/%/messages'
                          and response_body like '{%'""").update();
    }

    /** How many messages are still in plain words, for the release that drops the column. */
    void report() {
        var plain = jdbc.sql("select count(*) from messaging.messages where body is not null and body <> ''")
                .query(Long.class)
                .single();
        jdbc.sql("""
                        insert into messaging.sealing_progress (only_row, plain_messages, counted_at)
                        values (true, :plain, :now)
                        on conflict (only_row) do update
                        set plain_messages = excluded.plain_messages, counted_at = excluded.counted_at""")
                .param("plain", plain)
                .param("now", Timestamp.from(clock.instant()))
                .update();
    }

    /** Seals up to {@code batch} messages that still have plain words; how many it found. */
    int sealPlain(int batch) {
        var plain = jdbc.sql("""
                        select id, thread_id, body from messaging.messages
                        where body_sealed is null and body is not null and body <> '' order by id limit :batch""")
                .param("batch", batch)
                .query((rs, n) -> new Plain(
                        rs.getObject("id", UUID.class), rs.getObject("thread_id", UUID.class), rs.getString("body")))
                .list();
        for (var row : plain) {
            jdbc.sql("""
                            update messaging.messages set body_sealed = :sealed, body = null
                            where id = :id and body_sealed is null and body = :body""")
                    .param("sealed", seal.seal(row.threadId(), row.id(), row.body()))
                    .param("id", row.id())
                    .param("body", row.body())
                    .update();
        }
        return plain.size();
    }
}
