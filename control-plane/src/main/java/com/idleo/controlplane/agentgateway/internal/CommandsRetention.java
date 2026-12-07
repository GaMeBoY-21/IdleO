package com.idleo.controlplane.agentgateway.internal;

import com.idleo.controlplane.RetentionPeriods;
import com.idleo.controlplane.RetentionRule;
import java.sql.Timestamp;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Messages to agents are kept a while after they were delivered or given up on, and then deleted (ADR 0037): a
 * StartSession holds the renter's parameters and input links. One waiting to be sent, or for its Ack, is never deleted;
 * an Offer has no Ack, so it's done once it's sent.
 */
@Configuration(proxyBeanMethods = false)
class CommandsRetention {

    @Bean
    RetentionRule agentCommandsRule(JdbcClient jdbc, RetentionPeriods periods) {
        return RetentionRule.of(
                "agent-commands",
                now -> jdbc.sql("""
                                delete from agentgateway.agent_commands
                                where created_at < :before
                                  and (status in ('acked', 'expired', 'withdrawn')
                                    or (status = 'sent' and not requires_ack))
                                """)
                        .param("before", Timestamp.from(now.minus(periods.of("agent-commands"))))
                        .update());
    }
}
