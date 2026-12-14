package com.idleo.controlplane.messaging.internal;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Seals the words of messages written before they were sealed (ADR 0079), and any the release before writes during a
 * canary (ADR 0046), a batch at a time: each row is sealed and its plain words emptied in one update that matches only
 * while it's still plain, so two replicas never seal one twice. Once a release finds none left, a later one drops the
 * plain column.
 */
@Component
class MessageSealing {

    static final int BATCH = 200;

    private record Plain(UUID id, UUID threadId, String body) {}

    private final JdbcClient jdbc;
    private final MessageSeal seal;

    MessageSealing(JdbcClient jdbc, MessageSeal seal) {
        this.jdbc = jdbc;
        this.seal = seal;
    }

    @Scheduled(fixedDelayString = "${messaging.seal-plain-every:5m}")
    void sealAll() {
        while (sealPlain(BATCH) == BATCH) {
            Thread.yield();
        }
    }

    /** Seals up to {@code batch} messages that still have plain words; how many it found. */
    int sealPlain(int batch) {
        var plain = jdbc.sql("""
                        select id, thread_id, body from messaging.messages
                        where body_sealed is null and body is not null and body <> '' limit :batch""")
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
