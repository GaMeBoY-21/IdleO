package com.idleo.controlplane.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Once a day, tells people about keys nobody has used for {@code identity.api-keys.unused-after} (ADR 0088). */
@Component
class UnusedKeys {

    private static final Logger log = LoggerFactory.getLogger(UnusedKeys.class);

    private final ApiKeyStore keys;
    private final IdentityProperties properties;

    UnusedKeys(ApiKeyStore keys, IdentityProperties properties) {
        this.keys = keys;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${identity.api-keys.look-every:24h}", initialDelayString = "PT5M")
    void tell() {
        try {
            while (keys.tellUnused(properties.apiKeys().unusedAfter()) > 0) {
                // The next hundred.
            }
        } catch (RuntimeException e) {
            log.warn("Couldn't tell people about their unused API keys; it runs again tomorrow", e);
        }
    }
}
