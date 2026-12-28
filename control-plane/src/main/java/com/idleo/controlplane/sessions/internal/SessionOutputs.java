package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * An ended session's outputs for its renter (ADR 0016): the files its last attempt wrote under
 * {@code outputs/}, each with a short-lived pre-signed download link. Pre-signed links are right here: each
 * is a single-object download for the renter, unlike the agent's scoped uploads. A job that failed or was stopped has what
 * its laptop could save of them (ADR 0091), which may be nothing.
 */
@Component
class SessionOutputs {

    private final SessionService sessions;
    private final SessionStorage storage;
    private final StorageProperties properties;
    private final SessionStore store;
    private final Checkpoints checkpoints;

    SessionOutputs(
            SessionService sessions,
            SessionStorage storage,
            StorageProperties properties,
            SessionStore store,
            Checkpoints checkpoints) {
        this.checkpoints = checkpoints;
        this.sessions = sessions;
        this.storage = storage;
        this.properties = properties;
        this.store = store;
    }

    record Output(String path, long sizeBytes, String url) {}

    /**
     * @param checkpoint whether these are the last checkpoint its job saved, not its results: what there is of a job that
     *     stopped because its laptop was lost (ADR 0087)
     */
    record Outputs(UUID sessionId, int attempt, Instant linksExpireAt, List<Output> files, boolean checkpoint) {}

    /**
     * The outputs of the renter's session; 404 if it isn't theirs, 409 unless it's COMPLETED or FAILED. One that lost its
     * laptop and was to stop gives what it had saved instead, while its checkpoints are kept (7 days).
     */
    Outputs of(UUID renterId, UUID sessionId) {
        var session = sessions.owned(renterId, sessionId);
        boolean stoppedWithItsLaptop = HostLosses.LOST_AND_STOPPED.equals(session.errorCode());
        if (session.state() != SessionState.COMPLETED && session.state() != SessionState.FAILED) {
            throw ApiProblem.of(
                    Problem.OUTPUTS_NOT_READY,
                    "Outputs can be downloaded once the session is COMPLETED or FAILED; it's " + session.state() + ".");
        }
        var prefix = stoppedWithItsLaptop
                ? checkpoints
                        .newest(sessionId, session.attempt())
                        .map(newest -> StorageLayout.checkpointFolder(sessionId, session.attempt(), newest.seq()))
                        .orElse(null)
                : StorageLayout.outputsPrefix(sessionId, session.attempt());
        var ttl = properties.downloadLinkTtl();
        var expiresAt = store.now().plus(ttl);
        if (prefix == null) {
            return new Outputs(sessionId, session.attempt(), expiresAt, List.of(), true);
        }
        var files = storage.list(prefix).stream()
                .filter(object -> !object.key().equals(prefix + StorageLayout.COMPLETE))
                .map(object -> new Output(
                        object.key().substring(prefix.length()),
                        object.size(),
                        storage.downloadLink(object.key(), ttl).toString()))
                .toList();
        return new Outputs(sessionId, session.attempt(), expiresAt, files, stoppedWithItsLaptop);
    }
}
