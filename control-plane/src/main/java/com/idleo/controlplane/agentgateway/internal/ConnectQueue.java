package com.idleo.controlplane.agentgateway.internal;

import io.grpc.Status;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * How many agents may be connecting to this instance at once (ADR 0065). Each takes some twenty statements, from its
 * certificate to its first commands, and the whole fleet comes back together after an outage: without a limit they'd take every
 * database connection from the people using the API, and each other's. The rest wait their turn, and one that has waited {@code
 * agentgateway.connect-wait} is told the server is busy: its agent tries again after a longer, random delay.
 */
@Component
class ConnectQueue {

    static final Status BUSY = Status.UNAVAILABLE.withDescription("Many agents are connecting; try again shortly.");

    private final Semaphore places;
    private final long waitMillis;
    private final AgentGatewayMetrics metrics;

    ConnectQueue(AgentGatewayProperties properties, AgentGatewayMetrics metrics) {
        this.places = new Semaphore(properties.connectsAtOnce(), true);
        this.waitMillis = properties.connectWait().toMillis();
        this.metrics = metrics;
        metrics.connectsWaiting(places);
    }

    /** Waits for a place; false, counted, if none came free in time. Every true is followed by {@link #leave}. */
    boolean enter() {
        try {
            if (places.tryAcquire(waitMillis, TimeUnit.MILLISECONDS)) {
                return true;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        metrics.connectRefused("busy");
        return false;
    }

    void leave() {
        places.release();
    }
}
