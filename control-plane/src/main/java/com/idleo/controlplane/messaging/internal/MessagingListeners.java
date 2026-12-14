package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.hosts.HostGpus;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.identity.UsernameChanged;
import com.idleo.controlplane.sessions.MeteredSessions;
import com.idleo.controlplane.sessions.SessionEnded;
import com.idleo.controlplane.sessions.SessionStarted;
import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * What opens a thread and what goes in one without being written (ADR 0078). A thread opens only when a session between
 * the two really ran: at its minute 0, and again when it ends, for a session that moved to another host's laptop. Who
 * they were and on what GPU is asked of the sessions and hosts modules' ports, never their tables. Each listener is
 * durable and safe to run twice.
 */
@Component
class MessagingListeners {

    private final Conversations conversations;
    private final MeteredSessions sessions;
    private final HostOwners owners;
    private final HostGpus gpus;
    private final MessageStreams streams;

    MessagingListeners(
            Conversations conversations,
            MeteredSessions sessions,
            HostOwners owners,
            HostGpus gpus,
            MessageStreams streams) {
        this.conversations = conversations;
        this.sessions = sessions;
        this.owners = owners;
        this.gpus = gpus;
        this.streams = streams;
    }

    @ApplicationModuleListener
    void on(SessionStarted event) {
        sessions.session(event.sessionId())
                .filter(session -> session.startedAt() != null && session.hostId() != null)
                .ifPresent(session ->
                        open(session.sessionId(), session.renterId(), session.hostId(), session.startedAt()));
    }

    @ApplicationModuleListener
    void on(SessionEnded event) {
        open(event.sessionId(), event.renterId(), event.hostId(), event.startedAt());
    }

    /** The account's new name, once, in each of its threads: the other side learns of it where they talk. */
    @ApplicationModuleListener
    void on(UsernameChanged event) {
        if (event.to() != null) {
            conversations.renamed(event.account(), event.to());
        }
    }

    private void open(UUID sessionId, UUID renterId, UUID hostId, Instant startedAt) {
        owners.ownerOf(hostId)
                // Someone renting their own laptop has nobody to talk to.
                .filter(owner -> !owner.equals(renterId))
                .ifPresent(owner -> {
                    conversations.open(
                            sessionId,
                            renterId,
                            owner,
                            gpus.largest(hostId).map(HostGpus.Gpu::model).orElse(null),
                            startedAt);
                    streams.changed(java.util.List.of(renterId, owner));
                });
    }
}
