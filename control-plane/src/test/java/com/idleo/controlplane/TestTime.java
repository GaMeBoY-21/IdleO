package com.idleo.controlplane;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;

/**
 * The running test's "now", for helpers that have no context of their own: its application's clock while a test runs
 * ({@link AtTheTestsTime}), the real time outside one.
 */
public final class TestTime {

    private static volatile Clock clock = Clock.systemUTC();

    private TestTime() {}

    static void use(Clock testClock) {
        clock = testClock;
    }

    static void reset() {
        clock = Clock.systemUTC();
    }

    public static Instant now() {
        return clock.instant();
    }

    /** {@link #now()}, to bind into SQL in place of the database's own {@code now()}. */
    public static Timestamp sqlNow() {
        return Timestamp.from(now());
    }
}
