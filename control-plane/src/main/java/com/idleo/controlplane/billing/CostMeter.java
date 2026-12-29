package com.idleo.controlplane.billing;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What a module knows of what sessions cost us (ADR 0100): it counts, from its own tables and never money; billing puts
 * the price on each count. Each module that meters something declares one; all read the standby.
 */
public interface CostMeter {

    /**
     * What one session used.
     *
     * @param byteDays what it keeps in storage: bytes times the days each is kept
     * @param writes objects written to storage
     * @param emails emails sent about it
     */
    record Usage(long byteDays, long writes, long emails) {

        public static final Usage NONE = new Usage(0, 0, 0);

        public Usage plus(Usage other) {
            return new Usage(byteDays + other.byteDays, writes + other.writes, emails + other.emails);
        }
    }

    /** A cost that belongs to no one session: which price it takes, and how many of them. */
    record Counted(String price, long count) {}

    /** What each of these sessions used; one with nothing needn't be in the map. */
    default Map<UUID, Usage> sessions(Collection<UUID> sessionIds) {
        return Map.of();
    }

    /** What was done from {@code from} to {@code to} that no session pays for. */
    default List<Counted> between(Instant from, Instant to) {
        return List.of();
    }
}
