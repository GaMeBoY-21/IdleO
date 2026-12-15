package com.idleo.controlplane.hosts;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A host's rating from its renters (ADR 0028), for its owner's view of the machine and for its score (ADR 0041). The
 * hosts module declares this port and the trust module implements it, because ratings are trust's, and a dependency
 * from hosts on trust would point the wrong way. It never says who rated or what they wrote.
 */
public interface HostRatings {

    /**
     * What a host's owner sees.
     *
     * @param averageStars the mean of the stars, to one decimal place
     * @param countAtLeast how many ratings it's the mean of, rounded down to a multiple of 5 ("20+ ratings")
     * @param stars how many gave each number of stars, 5 first, each rounded down to a multiple of 5 (0 below 5)
     * @param tags the quick tags tapped at least 5 times, most first, each count rounded down to a multiple of 5
     */
    record Rating(BigDecimal averageStars, int countAtLeast, List<StarCount> stars, List<TagCount> tags) {}

    /** How many renters gave {@code stars}, rounded down to a multiple of 5. */
    record StarCount(int stars, int countAtLeast) {}

    /**
     * How many renters tapped a quick tag, rounded down to a multiple of 5.
     *
     * @param good whether it's a good tag (4 or 5 stars) rather than a problem
     */
    record TagCount(String tag, boolean good, int countAtLeast) {}

    /**
     * A host's ratings for its score, never shown to anyone: their number and the sum of their stars.
     *
     * @param count how many of its sessions that ended in the last 90 days were rated
     * @param sumOfStars their stars added up
     */
    record Stars(int count, int sumOfStars) {}

    /**
     * The ratings of these hosts' sessions that ended in the last 90 days, as worked out at the last daily refresh; a
     * host with fewer than 5 such ratings isn't in the map. Between refreshes nothing changes, so no one rating can be
     * picked out by watching the figures move after a session.
     */
    Map<UUID, Rating> of(Collection<UUID> hostIds);

    /**
     * The same ratings for the score, as they are now: for the score's own arithmetic only, whose owner sees a word
     * (Good, Fair, New). A host with none isn't in the map.
     */
    Map<UUID, Stars> starsOf(Collection<UUID> hostIds);
}
