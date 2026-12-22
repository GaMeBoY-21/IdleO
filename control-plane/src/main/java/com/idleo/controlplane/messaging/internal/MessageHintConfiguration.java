package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.ValkeyHints;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/** Each web instance hears message hints for its open streams, subscribed in the background. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
class MessageHintConfiguration {

    @Bean
    RedisMessageListenerContainer messageHintListener(RedisConnectionFactory connections, MessageHints hints) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connections);
        container.addMessageListener(hints, new ChannelTopic(MessageHints.CHANNEL));
        container.setAutoStartup(false);
        return container;
    }

    @Bean
    SmartLifecycle messageHintSubscription(RedisMessageListenerContainer messageHintListener) {
        return ValkeyHints.subscribeInBackground(messageHintListener, "message-hint");
    }
}
