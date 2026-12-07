package com.idleo.controlplane;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;

/** {@link OutsideServices} for a test that makes a client itself. */
public final class TestOutside {

    private TestOutside() {}

    public static OutsideServices services() {
        return new OutsideServices(Duration.ZERO, new SimpleMeterRegistry());
    }
}
