package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.AfterCommit;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Sessions' meters (ADR 0036), each counted once its change has committed:
 *
 * <ul>
 *   <li>{@code sessions.started}: sessions that reached minute 0;
 *   <li>{@code sessions.resumed}: later attempts that ran, after a lost host;
 *   <li>{@code sessions.ended}: sessions that reached a final state, by {@code state} and {@code reason}, the code
 *       its ending is told by (api/endings.json): succeeded is {@code state=COMPLETED}, failed by code is
 *       {@code state=FAILED} by {@code reason}, stopped is the reason a renter, an operator or credit gave;
 *   <li>{@code sessions.time-to-gpu}: from booking to a host accepting its first offer, by {@code host_free}: whether
 *       a matching host was free when it was booked (the objective counts only those, ADR 0076);
 *   <li>{@code sessions.time-to-first-log}: from booking to the first log chunk of its first attempt;
 *   <li>{@code sessions.accept-to-running}: from a GPU taking an attempt on to its job running.
 * </ul>
 *
 * <p>And each rental's first run leaves one trace ({@link RentalTrace}).
 */
@Component
class SessionMetrics {

    /** A reason is a code; anything else (never expected) is counted as {@code other}, so it can't add series. */
    private static final Pattern CODE = Pattern.compile("[a-z][a-z_]{0,39}");

    private final MeterRegistry registry;
    private final Timer timeToGpuHostFree;
    private final Timer timeToGpuNoneFree;
    private final Timer timeToFirstLog;
    private final Timer acceptToRunning;
    private final RentalTrace trace;

    SessionMetrics(MeterRegistry registry, RentalTrace trace) {
        this.registry = registry;
        this.trace = trace;
        this.acceptToRunning = Timer.builder("sessions.accept-to-running")
                .description("From a GPU accepting an attempt's offer to its job running")
                .register(registry);
        this.timeToGpuHostFree = timeToGpu(registry, true);
        this.timeToGpuNoneFree = timeToGpu(registry, false);
        this.timeToFirstLog = Timer.builder("sessions.time-to-first-log")
                .description("From booking to the first log chunk of the session's first attempt")
                .register(registry);
    }

    void ended(SessionState state, String reason) {
        var code = CODE.matcher(reason).matches() ? reason : "other";
        AfterCommit.run(() -> registry.counter("sessions.ended", "state", state.name(), "reason", code)
                .increment());
    }

    void started() {
        AfterCommit.run(() -> registry.counter("sessions.started").increment());
    }

    void resumed() {
        AfterCommit.run(() -> registry.counter("sessions.resumed").increment());
    }

    private static Timer timeToGpu(MeterRegistry registry, boolean hostFree) {
        return Timer.builder("sessions.time-to-gpu")
                .description("From booking to a host accepting the session's first offer")
                .tag("host_free", String.valueOf(hostFree))
                .register(registry);
    }

    void gpuFound(Duration sinceBooking, boolean hostFreeAtBooking) {
        var timer = hostFreeAtBooking ? timeToGpuHostFree : timeToGpuNoneFree;
        AfterCommit.run(() -> timer.record(sinceBooking));
    }

    /** An attempt's job is running; {@code booked} is the rental's booking, whichever the attempt. */
    void running(
            UUID sessionId, int attempt, Instant booked, Instant accepted, @Nullable Instant sent, Instant running) {
        AfterCommit.run(() -> {
            acceptToRunning.record(Duration.between(accepted, running));
            if (attempt == 1) {
                trace.record(sessionId, booked, accepted, sent, running);
            }
        });
    }

    void firstLog(Duration sinceBooking) {
        AfterCommit.run(() -> timeToFirstLog.record(sinceBooking));
    }
}
