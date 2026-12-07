package com.idleo.controlplane.agentgateway.internal;

import io.grpc.Status;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;

/**
 * Tells every agent connected to this instance to reconnect as it stops (a rolling update, ADR 0045), before the gRPC
 * server begins its own graceful shutdown. Agent streams never end on their own, so without this the server would wait
 * out its whole grace period and then cut them. {@code UNAVAILABLE} is the agent's ordinary retry: it reconnects after
 * a jittered delay (agent/src/backoff.rs), and the load balancer sends it to an instance that's still serving. The
 * agent's lease outlives the gap, so its session runs on.
 *
 * <p>At most {@link #A_SECOND} of them a second, unless that would take longer than {@link #AT_MOST}: thousands told at once
 * would all reach the other instances within the second their first delay is drawn from (ADR 0065).
 *
 * <p>The context publishes this event before it stops any lifecycle, the gRPC server's included.
 */
@Component
class ReconnectOnShutdown implements ApplicationListener<ContextClosedEvent> {

    static final Status RESTARTING = Status.UNAVAILABLE.withDescription("This control plane is stopping; reconnect.");

    static final int A_SECOND = 200;
    /** Inside the pod's grace period, with its preStop wait and the HTTP drain (deploy/helm/idleo/values.yaml). */
    static final Duration AT_MOST = Duration.ofSeconds(20);

    private static final Logger log = LoggerFactory.getLogger(ReconnectOnShutdown.class);

    private final ConnectedAgents connected;

    ReconnectOnShutdown(ConnectedAgents connected) {
        this.connected = connected;
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        var hosts = connected.hostIds();
        long began = System.nanoTime();
        double nanosEach = Math.min(1e9 / A_SECOND, (double) AT_MOST.toNanos() / Math.max(1, hosts.size()));
        int told = 0;
        for (var hostId : hosts) {
            var stream = connected.get(hostId);
            if (stream != null) {
                stream.close(RESTARTING, "shutdown");
            }
            long early = began + (long) (++told * nanosEach) - System.nanoTime();
            // In steps of a twentieth of a second, so a handful are told at once.
            if (early > 50_000_000) {
                LockSupport.parkNanos(early);
            }
        }
        if (!hosts.isEmpty()) {
            log.info("Told {} connected agents to reconnect elsewhere", hosts.size());
        }
    }
}
