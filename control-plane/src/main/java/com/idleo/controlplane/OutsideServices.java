package com.idleo.controlplane;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Makes each client its {@link OutsideService}, once, as the client is made. */
@Component
public class OutsideServices {

    private final Duration pause;
    private final MeterRegistry meters;

    OutsideServices(@Value("${outside-services.pause}") Duration pause, MeterRegistry meters) {
        this.pause = pause;
        this.meters = meters;
    }

    /** The service called {@code name} in the meters, called at most {@code atOnce} times at once from this instance. */
    public OutsideService service(String name, int atOnce) {
        return new OutsideService(name, atOnce, pause, meters, System::nanoTime);
    }
}
