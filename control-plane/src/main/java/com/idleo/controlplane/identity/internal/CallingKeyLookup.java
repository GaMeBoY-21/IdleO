package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.identity.CallingKeys;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

@Component
class CallingKeyLookup implements CallingKeys {

    private final ApiKeyStore keys;

    CallingKeyLookup(ApiKeyStore keys) {
        this.keys = keys;
    }

    @Override
    public Optional<CallingKey> of(@Nullable Authentication authentication) {
        return authentication instanceof IdentityAuthenticationToken token
                ? token.key().map(key -> new CallingKey(key.keyId(), key.perMonth()))
                : Optional.empty();
    }

    @Override
    public boolean alive(UUID keyId) {
        return keys.alive(keyId);
    }
}
