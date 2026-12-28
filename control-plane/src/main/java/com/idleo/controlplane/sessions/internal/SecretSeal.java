package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.Sealer;
import java.security.SecureRandom;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Renters' secrets at rest (ADR 0088): the shared kernel's {@link Sealer} under {@code sessions.secrets.seal-key}, a key of
 * their own, bound to the row and its owner, so a sealed value copied to another row, or to another person's, doesn't open.
 * Opened in one place, {@link SessionStarts}, for the job that names it.
 */
@Component
class SecretSeal {

    private final Sealer sealer;
    private final boolean set;

    SecretSeal(@Value("${sessions.secrets.seal-key:}") @Nullable String configured) {
        this.set = configured != null && !configured.isBlank();
        this.sealer =
                new Sealer(configured, "sessions.secrets.seal-key (SESSIONS_SECRETS_SEALKEY)", new SecureRandom());
    }

    /** Whether there is a key: without one, nobody can save a secret, and the page says so. */
    boolean available() {
        return set;
    }

    byte[] seal(UUID userId, UUID secretId, String value) {
        return sealer.seal(associated(userId, secretId), value);
    }

    String open(UUID userId, UUID secretId, byte[] sealed) {
        return sealer.open(associated(userId, secretId), sealed);
    }

    private static String associated(UUID userId, UUID secretId) {
        return "sessions.secrets/" + userId + "/" + secretId;
    }
}
