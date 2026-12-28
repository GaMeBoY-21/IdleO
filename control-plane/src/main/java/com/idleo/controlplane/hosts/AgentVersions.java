package com.idleo.controlplane.hosts;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Where each version of the Windows app stands (ADR 0094), decided in this one place: the releases say which versions are
 * current and supported, the oldest one we support and an admin's marks say which must update or are blocked.
 */
public interface AgentVersions {

    enum State {
        /** The newest release that reached every laptop, or newer. */
        CURRENT,
        /** One of the two releases before it: gets jobs, and updates when idle. */
        SUPPORTED,
        /** No new jobs until it has updated; a running one finishes. */
        MUST_UPDATE,
        /** No jobs, and a running one stops: it connects only to update. */
        BLOCKED;

        public boolean takesJobs() {
            return this == CURRENT || this == SUPPORTED;
        }
    }

    /**
     * @param message what the host is told, in the admin's words, when an admin marked the version
     */
    record Standing(State state, @Nullable String message) {

        /** Why the host gets no new jobs, in plain words: the admin's if it was marked, null while it gets them. */
        public @Nullable String notice() {
            if (state.takesJobs()) {
                return null;
            }
            if (message != null) {
                return message;
            }
            return state == State.BLOCKED
                    ? "This version of the app is blocked. It takes no jobs until it has updated."
                    : "This version of the app is too old for new jobs. It updates itself while no job is running.";
        }
    }

    /** Where {@code version} stands now; one that can't be read must update. */
    Standing of(String version);

    /** Where the app this host last connected with stands; empty for one that never has. */
    Optional<Standing> ofHost(UUID hostId);

    /** Those of these hosts whose app is a blocked version: their leases aren't renewed. */
    Set<UUID> blockedAmong(Collection<UUID> hostIds);
}
