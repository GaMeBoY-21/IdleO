package com.idleo.controlplane;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * A service outside the cluster (ADR 0065): the payment partner, object storage, the sign-in provider. Each can be slow or
 * gone, and some are called while a database connection is held, so a slow one could take every connection and the whole API
 * with it. Two rules keep it to itself:
 *
 * <ul>
 *   <li>at most {@code atOnce} calls to it at a time from this instance, fewer than the database's connections; another waits
 *       {@link #WAIT_MILLIS} for a place;
 *   <li>after {@link #FAILURES} failures in a row it isn't called for {@code outside-services.pause}; then one call tries
 *       it, and the rest follow only if that one succeeds.
 * </ul>
 *
 * <p>A call refused here was never sent, and fails as one that couldn't connect: {@link Unavailable} is an {@link IOException}.
 * The call itself must have a timeout. {@code outside.calls}, by {@code service} and {@code outcome} (ok, failed or refused), and
 * {@code outside.paused} (1 while it isn't called) are its meters.
 */
public final class OutsideService {

    static final int FAILURES = 5;
    static final long WAIT_MILLIS = 500;

    /** Not called: too many calls to it are waiting already, or it has been failing. */
    public static final class Unavailable extends IOException {
        private static final long serialVersionUID = 1L;

        Unavailable(String message) {
            super(message);
        }
    }

    /** A call to the service, with its own timeout. */
    @FunctionalInterface
    public interface Call<T> {
        T run() throws IOException, InterruptedException;
    }

    private static final long CALLING = Long.MIN_VALUE;

    private final String name;
    private final Semaphore places;
    private final MeterRegistry meters;
    private final long pauseNanos;
    private final LongSupplier nanoTime;
    private final AtomicInteger failuresInARow = new AtomicInteger();
    /** When it may be tried again, in {@link System#nanoTime}; {@link #CALLING} while it's called as usual. */
    private final AtomicLong pausedUntil = new AtomicLong(CALLING);

    OutsideService(String name, int atOnce, Duration pause, MeterRegistry meters, LongSupplier nanoTime) {
        this.name = name;
        this.places = new Semaphore(atOnce, true);
        this.meters = meters;
        this.pauseNanos = pause.toNanos();
        this.nanoTime = nanoTime;
        Gauge.builder("outside.paused", pausedUntil, until -> until.get() == CALLING ? 0 : 1)
                .description("1 while calls to the service are held back because it keeps failing")
                .tag("service", name)
                .register(meters);
    }

    /** Calls it; {@code failed} says which answers mean the service itself is failing (a 5xx), and those are still returned. */
    public <T> T call(Call<T> call, Predicate<T> failed) throws IOException, InterruptedException {
        long until = pausedUntil.get();
        if (until != CALLING) {
            long now = nanoTime.getAsLong();
            // One caller takes the try, by moving the pause on; the rest are refused until it has answered.
            if (now - until < 0 || !pausedUntil.compareAndSet(until, now + pauseNanos)) {
                throw refused(" keeps failing, so it isn't called for a few seconds");
            }
        }
        if (!places.tryAcquire(WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
            throw refused(" has as many calls waiting as it may");
        }
        try {
            var answer = call.run();
            if (failed.test(answer)) {
                failed();
            } else {
                answered();
            }
            return answer;
        } catch (IOException | RuntimeException e) {
            failed();
            throw e;
        } finally {
            places.release();
        }
    }

    private Unavailable refused(String why) {
        count("refused");
        return new Unavailable(name + why);
    }

    private void answered() {
        count("ok");
        failuresInARow.set(0);
        pausedUntil.set(CALLING);
    }

    private void failed() {
        count("failed");
        if (failuresInARow.incrementAndGet() >= FAILURES) {
            pausedUntil.set(nanoTime.getAsLong() + pauseNanos);
        }
    }

    private void count(String outcome) {
        meters.counter("outside.calls", "service", name, "outcome", outcome).increment();
    }
}
