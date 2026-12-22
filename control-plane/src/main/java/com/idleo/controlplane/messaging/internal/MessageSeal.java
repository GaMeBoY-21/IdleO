package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.Sealer;
import java.security.SecureRandom;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Messages' words at rest (ADR 0079): the shared kernel's {@link Sealer} under {@code messaging.seal-key}, a key of their
 * own, with the thread and the message as associated data, so a sealed body copied to another row, or another thread,
 * doesn't open. Sealing is after the contact-details check; opening is only in the server, for the two people, the
 * export and a reported thread's admin. Without a key (a command-line run that never touches a message) it refuses only
 * when it's used; the prod profile refuses to start without one.
 */
@Component
class MessageSeal {

    private final Sealer sealer;

    MessageSeal(@Value("${messaging.seal-key:}") @Nullable String configured) {
        this.sealer = new Sealer(configured, "messaging.seal-key (MESSAGING_SEALKEY)", new SecureRandom());
    }

    byte[] seal(UUID threadId, UUID messageId, String body) {
        return sealer.seal(associated(threadId, messageId), body);
    }

    /**
     * A message's words: opened from {@code sealed} when it's there, else the plain words a row written before sealing
     * still has (until the backfill seals it), else none (an erased line).
     */
    String open(UUID threadId, UUID messageId, byte @Nullable [] sealed, @Nullable String plain) {
        if (sealed != null) {
            return sealer.open(associated(threadId, messageId), sealed);
        }
        return plain == null ? "" : plain;
    }

    /** A version's words: bound to the version too, so it can't be passed off as the message itself. */
    byte[] sealVersion(UUID threadId, UUID messageId, UUID versionId, String body) {
        return sealer.seal(version(threadId, messageId, versionId), body);
    }

    String openVersion(UUID threadId, UUID messageId, UUID versionId, byte[] sealed) {
        return sealer.open(version(threadId, messageId, versionId), sealed);
    }

    private static String version(UUID threadId, UUID messageId, UUID versionId) {
        return "messaging.message_versions/" + threadId + "/" + messageId + "/" + versionId;
    }

    /**
     * What a send's Idempotency-Key record knows the request by: keyed, so a short message ("ok", "thanks") can't be
     * found from its hash by trying words.
     */
    byte[] fingerprint(String request) {
        return sealer.lookup("messaging.send/" + request);
    }

    private static String associated(UUID threadId, UUID messageId) {
        return "messaging.messages/" + threadId + "/" + messageId;
    }
}
