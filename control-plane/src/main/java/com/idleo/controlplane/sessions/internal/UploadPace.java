package com.idleo.controlplane.sessions.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * How fast uploads in pieces have been arriving, and so how long the rest should take: the one answer to it (ADR 0104),
 * from the pieces the server has seen in storage, never from what a page says.
 */
@Component
class UploadPace {

    /** The stretch of arrivals a speed is measured over. */
    private static final Duration WINDOW = Duration.ofMinutes(2);

    /** The longer stretch the speed before a silence is measured over. */
    private static final Duration BEFORE_A_SILENCE = Duration.ofMinutes(5);

    /** A browser, the CLI and the SDK send this many pieces of an upload at once, which can land together. */
    private static final int PIECES_AT_ONCE = 3;

    /** A speed is read from the arrivals of the last {@link #WINDOW}, or this many if they reach further back. */
    private static final int PIECES_JUDGED = 12;

    /**
     * How many pieces' worth must have arrived after the anchor: a piece part sent by then is counted whole, so a
     * stretch with less than this in it can read far too fast.
     */
    private static final int PIECES_TO_GO_BY = 2 * PIECES_AT_ONCE;

    /** Arrivals closer together than this were recorded together, and say nothing about the line. */
    private static final Duration SHORTEST_SPAN = Duration.ofSeconds(10);

    /** More than the window holds on a fast line, so not every piece of a big upload is read each time. */
    private static final int MOST_READ = 500;

    private final UploadPieceStore pieces;
    private final UploadProperties properties;
    private final Clock clock;

    UploadPace(UploadPieceStore pieces, UploadProperties properties, Clock clock) {
        this.pieces = pieces;
        this.properties = properties;
        this.clock = clock;
    }

    /** The bytes of these uploads that storage doesn't have yet. */
    long missing(List<UploadStore.Upload> uploads) {
        return uploads.stream()
                .filter(upload -> upload.status() == UploadStore.Status.PENDING)
                .mapToLong(upload -> upload.sizeBytes() - pieces.arrivedBytes(upload.id()))
                .sum();
    }

    /**
     * How long the rest of these uploads should take at the speed their pieces have been arriving: zero when nothing is
     * missing, empty when there's no speed worth saying yet.
     */
    Optional<Duration> left(List<UploadStore.Upload> uploads) {
        long missing = missing(uploads);
        if (missing <= 0) {
            return Optional.of(Duration.ZERO);
        }
        return settledSpeed(uploads, Instant.now(clock)).map(speed -> at(missing, speed));
    }

    /**
     * How long from now until renting opens: zero when it's open, empty when there's no speed to go by yet.
     */
    Optional<Duration> untilRenting(List<UploadStore.Upload> uploads) {
        var settled = left(uploads).map(left -> {
            var wait = left.minus(properties.rentWhenLeft());
            return wait.isNegative() ? Duration.ZERO : wait;
        });
        if (settled.isPresent()) {
            return settled;
        }
        // Too early for a figure. Counted from the upload's start the speed only reads low, so it can open renting on
        // a short upload, but never says how long a wait there is.
        long missing = missing(uploads);
        return speed(uploads, Instant.now(clock), WINDOW)
                .filter(speed -> at(missing, speed).compareTo(properties.rentWhenLeft()) <= 0)
                .map(speed -> Duration.ZERO);
    }

    /**
     * How long storage may get nothing new, pieces still missing, before the upload has stopped: the setting, or twice
     * what the pieces in flight take on a line so slow that the setting would call it stopped.
     *
     * @param lastArrival when the last piece arrived
     */
    Duration silenceAllowed(List<UploadStore.Upload> uploads, Instant lastArrival) {
        var allowed = properties.stalledAfter();
        var speed = speed(uploads, lastArrival, BEFORE_A_SILENCE);
        if (speed.isEmpty()) {
            return allowed;
        }
        long inFlight = PIECES_AT_ONCE * properties.pieceSize().toBytes();
        var twice = Duration.ofSeconds((long) Math.ceil(2 * inFlight / speed.get()));
        return twice.compareTo(allowed) > 0 ? twice : allowed;
    }

    private static Duration at(long bytes, double bytesPerSecond) {
        return Duration.ofSeconds((long) Math.ceil(bytes / bytesPerSecond));
    }

    /**
     * Bytes a second once the first pieces sent together are through: what arrived after them, over the time it took.
     * Counted from the start it would read far too low at first, with nearly everything sent still on its way. The
     * first {@link #PIECES_AT_ONCE} arrivals are the anchor. Empty until there's enough to go by, and after a silence long enough to mean the upload has stopped.
     */
    private Optional<Double> settledSpeed(List<UploadStore.Upload> uploads, Instant now) {
        List<UUID> ids = uploads.stream().map(UploadStore.Upload::id).toList();
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        var newest = pieces.newest(ids, MOST_READ);
        var since = now.minus(WINDOW);
        int lately = (int)
                newest.stream().filter(arrival -> arrival.at().isAfter(since)).count();
        int judging = Math.min(newest.size(), Math.max(lately, PIECES_JUDGED));
        if (judging <= PIECES_AT_ONCE) {
            return Optional.empty();
        }
        var judged = newest.subList(newest.size() - judging, newest.size());
        var anchor = judged.get(PIECES_AT_ONCE - 1).at();
        var last = judged.getLast().at();
        var span = Duration.between(anchor, last);
        if (span.compareTo(SHORTEST_SPAN) < 0 || now.isAfter(last.plus(silenceAllowed(uploads, last)))) {
            return Optional.empty();
        }
        long bytes = judged.stream()
                .filter(arrival -> arrival.at().isAfter(anchor))
                .mapToLong(UploadPieceStore.Arrival::bytes)
                .sum();
        if (bytes < PIECES_TO_GO_BY * properties.pieceSize().toBytes()) {
            return Optional.empty();
        }
        return Optional.of(bytes / (span.toMillis() / 1000.0));
    }

    /** Bytes a second over the {@code window} ending at {@code end}, counted from the first upload's start if later. */
    private Optional<Double> speed(List<UploadStore.Upload> uploads, Instant end, Duration window) {
        List<UUID> ids = uploads.stream().map(UploadStore.Upload::id).toList();
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        var opened = uploads.stream()
                .map(UploadStore.Upload::createdAt)
                .min(Comparator.naturalOrder())
                .orElseThrow();
        var from = end.minus(window);
        var arrived = pieces.between(ids, from, end);
        if (arrived.bytes() == 0) {
            return Optional.empty();
        }
        var start = opened.isAfter(from) ? opened : from;
        double seconds = Math.max(1, Duration.between(start, end).toMillis() / 1000.0);
        return Optional.of(arrived.bytes() / seconds);
    }
}
