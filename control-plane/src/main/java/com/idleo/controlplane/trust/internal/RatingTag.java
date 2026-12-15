package com.idleo.controlplane.trust.internal;

import java.util.Arrays;
import java.util.Optional;

/**
 * The quick tags a renter taps after the stars (ADR 0028's addendum), in one place: their names in the API and the
 * database, and their kind. Good ones go with 4 or 5 stars, problems with 1 to 3, never the other way round.
 */
enum RatingTag {
    FAST("fast", Kind.GOOD),
    STABLE("stable", Kind.GOOD),
    STARTED_QUICKLY("started-quickly", Kind.GOOD),
    AS_DESCRIBED("as-described", Kind.GOOD),
    SLOW("slow", Kind.PROBLEM),
    DISCONNECTED("disconnected", Kind.PROBLEM),
    SLOW_TO_START("slow-to-start", Kind.PROBLEM),
    NOT_AS_DESCRIBED("not-as-described", Kind.PROBLEM);

    enum Kind {
        GOOD,
        PROBLEM
    }

    /** 4 stars and up is a good session; 3 and under had a problem. */
    static final int GOOD_FROM = 4;

    private final String key;
    private final Kind kind;

    RatingTag(String key, Kind kind) {
        this.key = key;
        this.kind = kind;
    }

    String key() {
        return key;
    }

    Kind kind() {
        return kind;
    }

    /** The kind of tag that goes with these stars. */
    static Kind kindFor(int stars) {
        return stars >= GOOD_FROM ? Kind.GOOD : Kind.PROBLEM;
    }

    /** Whether this tag may go with these stars. */
    boolean fits(int stars) {
        return kind == kindFor(stars);
    }

    static Optional<RatingTag> of(String key) {
        return Arrays.stream(values()).filter(tag -> tag.key.equals(key)).findFirst();
    }
}
