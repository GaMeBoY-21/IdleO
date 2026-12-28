package com.idleo.controlplane.hosts;

import java.util.Optional;

/**
 * The oldest Windows and NVIDIA drivers a laptop may host on, as a signed file of its own in the release feed (ADR 0092): the
 * newest the hosts module has read from the {@code releases} bucket and verified against the release key. The agent gateway
 * asks it, once per connection and whenever a new one is cached ({@link HostMinimumsCached}), what to send an agent that holds
 * itself to an older one. The rule itself is the agent's: the laptop looks, says it is out of date, and gets no new session.
 */
public interface HostMinimums {

    /** A list to send in {@code UpdateHostMinimums}: its version, the file exactly as signed and its signature. */
    record Published(String version, byte[] minimums, byte[] signature) {

        public Published {
            minimums = minimums.clone();
            signature = signature.clone();
        }

        @Override
        public byte[] minimums() {
            return minimums.clone();
        }

        @Override
        public byte[] signature() {
            return signature.clone();
        }
    }

    /**
     * The list for an agent that holds itself to version {@code held}: only if it is newer, and never for an agent that names
     * none, which is a development machine or one too old to know the message.
     */
    Optional<Published> newerMinimums(String held);
}
