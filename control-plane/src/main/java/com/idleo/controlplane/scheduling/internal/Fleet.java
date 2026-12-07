package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.agentgateway.AgentPresence;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.sessions.SessionBookings;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Every listed host as the scheduler sees it, read once for everyone who asks within {@code scheduling.fleet-max-age}
 * (ADR 0065). Reading ten thousand hosts for each quote, availability and match was most of the server's work at launch
 * scale; read once every few seconds, it costs the same however many people ask.
 *
 * <p>So what it says may be a few seconds old, and nothing is decided on that alone: a match reads the hosts it's about to
 * offer again ({@link #read(Collection)}), and whoever finds no host that fits looks at a view begun after they asked
 * ({@link #since}) before saying so.
 */
@Component
class Fleet {

    /**
     * One listed host.
     *
     * @param agent its live agent; null when it has none, or presence wasn't known
     * @param busy it has a live session
     */
    record Host(SchedulableHosts.Candidate candidate, AgentPresence.@Nullable LiveAgent agent, boolean busy) {}

    /** The hosts, as read between {@code begunAt} and now; {@code presenceKnown} as {@link AgentPresence.Lookup#known}. */
    static final class View {
        private final List<Host> hosts;
        private final boolean presenceKnown;
        private final long begunAt;
        /** Hosts this instance has matched since: busy already, whatever was read. */
        private final Set<UUID> taken = ConcurrentHashMap.newKeySet();

        private View(List<Host> hosts, boolean presenceKnown, long begunAt) {
            this.hosts = hosts;
            this.presenceKnown = presenceKnown;
            this.begunAt = begunAt;
        }

        List<Host> hosts() {
            return hosts;
        }

        boolean presenceKnown() {
            return presenceKnown;
        }

        boolean taken(UUID hostId) {
            return taken.contains(hostId);
        }
    }

    /** While one caller reads a view that's due, the others use the last one, up to this many times the age. */
    private static final int STALE_WHILE_READING = 3;

    private final SchedulableHosts hosts;
    private final AgentPresence presence;
    private final SessionBookings sessions;
    private final long maxAgeNanos;
    private final ReentrantLock reading = new ReentrantLock();
    private volatile @Nullable View latest;

    Fleet(SchedulableHosts hosts, AgentPresence presence, SessionBookings sessions, SchedulingProperties properties) {
        this.hosts = hosts;
        this.presence = presence;
        this.sessions = sessions;
        this.maxAgeNanos = properties.fleetMaxAge().toNanos();
    }

    /** The fleet, at most a few seconds old. */
    View recent() {
        var held = latest;
        long now = System.nanoTime();
        if (held != null) {
            long age = now - held.begunAt;
            if (age < maxAgeNanos || (age < maxAgeNanos * STALE_WHILE_READING && reading.isLocked())) {
                return held;
            }
        }
        return begunAfter(now);
    }

    /**
     * The fleet as read by a look that began no earlier than {@code asked} ({@link System#nanoTime}): what was true since the
     * question, for an answer of "none". {@code view} itself, if it did.
     */
    View since(long asked, View view) {
        return view.begunAt - asked >= 0 ? view : begunAfter(asked);
    }

    private View begunAfter(long asked) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            // Never wait for another caller while holding a connection: they may be waiting for one.
            return keep(readAll());
        }
        reading.lock();
        try {
            var held = latest;
            if (held != null && held.begunAt - asked >= 0) {
                return held;
            }
            return keep(readAll());
        } finally {
            reading.unlock();
        }
    }

    private View keep(View view) {
        latest = view;
        return view;
    }

    private View readAll() {
        long begunAt = System.nanoTime();
        return view(hosts.listedForBatch(), sessions.hostsWithLiveSessions(), begunAt);
    }

    /** These hosts now, whatever the last view said; one no longer listed isn't in it. */
    View read(Collection<UUID> hostIds) {
        long begunAt = System.nanoTime();
        return view(hosts.listedForBatch(hostIds), sessions.hostsWithLiveSessions(hostIds), begunAt);
    }

    /** This instance has just matched the host: it isn't free in the view others are using. */
    void matched(UUID hostId) {
        var held = latest;
        if (held != null) {
            held.taken.add(hostId);
        }
    }

    private View view(List<SchedulableHosts.Candidate> listed, Set<UUID> busy, long begunAt) {
        var lookup = presence.lookup(
                listed.stream().map(SchedulableHosts.Candidate::hostId).toList());
        return new View(
                listed.stream()
                        .map(candidate -> new Host(
                                candidate, lookup.agents().get(candidate.hostId()), busy.contains(candidate.hostId())))
                        .toList(),
                lookup.known(),
                begunAt);
    }
}
