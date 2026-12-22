package com.idleo.controlplane.messaging.internal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * "These people's conversations changed", to every instance (ADR 0082), through {@code ValkeyHints}' pattern. Only ids
 * of accounts go on the wire. A hint is an optimisation: every stream reads again on its own timer.
 */
@Component
class MessageHints implements MessageListener {

    static final String CHANNEL = "messages:changes";

    private static final Logger log = LoggerFactory.getLogger(MessageHints.class);

    private final StringRedisTemplate redis;
    private final List<Consumer<Collection<UUID>>> listeners = new CopyOnWriteArrayList<>();

    MessageHints(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void publish(Collection<UUID> users) {
        try {
            redis.convertAndSend(CHANNEL, users.stream().map(UUID::toString).collect(Collectors.joining(",")));
        } catch (RuntimeException valkeyDown) {
            log.debug("Couldn't hint that conversations changed; streams read again anyway", valkeyDown);
        }
    }

    void listen(Consumer<Collection<UUID>> listener) {
        listeners.add(listener);
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        var users = new ArrayList<UUID>();
        try {
            for (var id : new String(message.getBody(), StandardCharsets.UTF_8).split(",", 10)) {
                users.add(UUID.fromString(id));
            }
        } catch (IllegalArgumentException notOurs) {
            log.warn("Ignored a message hint that isn't account ids");
            return;
        }
        listeners.forEach(listener -> listener.accept(users));
    }
}
