package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.RetentionPeriods;
import com.idleo.controlplane.RetentionRule;
import java.sql.Timestamp;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The messaging module's retention rules (ADR 0078, ADR 0082, ADR 0037): a thread goes two years after its last
 * message, with everything in it (its messages, their earlier versions and reactions, sessions, reads, blocks, reports
 * and emails sent about it); and the words of a message deleted for both are emptied a while after, unless a report
 * about that thread is still open.
 */
@Configuration(proxyBeanMethods = false)
class MessagingRetention {

    @Bean
    RetentionRule messageThreadsRule(JdbcClient jdbc, RetentionPeriods periods) {
        return RetentionRule.of(
                "message-threads",
                now -> jdbc.sql("delete from messaging.threads where active_at < :before")
                        .param("before", Timestamp.from(now.minus(periods.of("message-threads"))))
                        .update());
    }

    @Bean
    RetentionRule messageDeletedWordsRule(JdbcClient jdbc, RetentionPeriods periods) {
        return RetentionRule.of(
                "message-deleted-words",
                now -> jdbc.sql("""
                        delete from messaging.message_versions v using messaging.messages m
                        where m.id = v.message_id and m.deleted_at < :before
                          and not exists (select 1 from messaging.reports r
                                          where r.thread_id = v.thread_id and r.state = 'open')""")
                        .param("before", Timestamp.from(now.minus(periods.of("message-deleted-words"))))
                        .update());
    }
}
