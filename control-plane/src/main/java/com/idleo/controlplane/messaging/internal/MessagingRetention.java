package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.RetentionPeriods;
import com.idleo.controlplane.RetentionRule;
import java.sql.Timestamp;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The messaging module's retention rule (ADR 0078, ADR 0037): a thread goes two years after its last message, with
 * everything in it (its messages, sessions, reads, blocks, reports and emails sent about it).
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
}
