package com.idleo.controlplane.sessions;

import java.net.URL;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Files for support (ADR 0106): what a person uploaded to send with a message, read once, and support's own copy of what
 * it keeps of it. Storage is sessions' (ADR 0016), so it goes through here.
 */
public interface SupportFiles {

    /** One uploaded file, whole. */
    record Uploaded(String name, byte[] bytes) {}

    /** The person's own finished upload, made for support; empty for anything else. */
    Optional<Uploaded> uploaded(UUID user, UUID upload);

    /** Done with it: the upload is deleted. */
    void discard(UUID user, UUID upload);

    /** Keeps a copy under {@code key}, which starts with {@code support/}. */
    void keep(String key, byte[] bytes, String contentType);

    /** A link that downloads a kept copy, saved under {@code name}: never shown in the browser. */
    URL download(String key, String name, Duration ttl);

    void remove(String key);
}
