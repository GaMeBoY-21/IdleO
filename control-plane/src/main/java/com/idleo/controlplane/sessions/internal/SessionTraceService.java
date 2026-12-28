package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.sessions.SessionTraces;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** What storage received from an attempt, from its own listing (ADR 0093). */
@Service
class SessionTraceService implements SessionTraces {

    private final SessionStorage storage;

    SessionTraceService(SessionStorage storage) {
        this.storage = storage;
    }

    @Override
    public Trace of(UUID sessionId, int attempt) {
        return new Trace(
                received(storage.list(StorageLayout.logsPrefix(sessionId, attempt))),
                received(storage.list(StorageLayout.checkpointsPrefix(sessionId, attempt))),
                received(storage.list(StorageLayout.outputsPrefix(sessionId, attempt))));
    }

    /** Files with something in them: an empty one is no trace of work. */
    private static Received received(List<SessionStorage.StoredObject> objects) {
        var files = objects.stream().filter(object -> object.size() > 0).toList();
        return new Received(
                files.size(),
                files.stream().mapToLong(SessionStorage.StoredObject::size).sum(),
                files.stream()
                        .map(SessionStorage.StoredObject::lastModified)
                        .min(Comparator.<Instant>naturalOrder())
                        .orElse(null),
                files.stream()
                        .map(SessionStorage.StoredObject::lastModified)
                        .max(Comparator.<Instant>naturalOrder())
                        .orElse(null));
    }

    @Override
    public Optional<StoredOutput> output(UUID sessionId, int attempt, String path, int maxBytes) {
        var key = StorageLayout.outputsPrefix(sessionId, attempt) + path;
        return storage.list(key).stream()
                .filter(object -> object.key().equals(key) && object.size() <= maxBytes)
                .findFirst()
                .flatMap(object -> storage.read(key).map(content -> new StoredOutput(content, object.lastModified())));
    }
}
