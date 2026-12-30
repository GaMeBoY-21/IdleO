package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

/** The wait a renter is told (ADR 0104): read from pieces as they're recorded, several at a time. */
class UploadPaceTests {

    private static final long PIECE = 16L << 20;
    private static final long SIZE = 100 * PIECE;
    private static final Instant STARTED = Instant.parse("2026-12-30T10:00:00Z");

    private final UploadPieceStore pieces = mock(UploadPieceStore.class);
    private final UploadStore.Upload upload = new UploadStore.Upload(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "data",
            SIZE,
            1,
            PIECE,
            PIECE,
            UploadStore.Status.PENDING,
            "key",
            "hash",
            STARTED,
            null,
            null,
            STARTED.plus(Duration.ofDays(1)),
            0);

    /** A line that carries a piece in 13 seconds: the first recorded alone, then three at each third one's end. */
    private UploadPace after(int seconds, int... recordedAt) {
        var arrivals = new ArrayList<UploadPieceStore.Arrival>();
        for (int at : recordedAt) {
            arrivals.add(new UploadPieceStore.Arrival(PIECE, STARTED.plusSeconds(at)));
        }
        var now = STARTED.plusSeconds(seconds);
        when(pieces.newest(any(), anyInt())).thenReturn(List.copyOf(arrivals));
        when(pieces.arrivedBytes(any())).thenReturn(PIECE * recordedAt.length);
        when(pieces.between(any(), any(), any()))
                .thenReturn(new UploadPieceStore.Arrived(
                        PIECE * recordedAt.length, arrivals.getLast().at()));
        var properties = new UploadProperties(
                DataSize.ofMegabytes(32),
                Duration.ofMinutes(15),
                Duration.ofDays(1),
                Duration.ofDays(1),
                DataSize.ofGigabytes(20),
                100,
                DataSize.ofGigabytes(50),
                DataSize.ofMegabytes(16),
                Duration.ofMinutes(15),
                Duration.ofMinutes(2),
                Duration.ofMinutes(45));
        return new UploadPace(pieces, properties, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void noWaitIsSaidUntilTheFirstPiecesSentTogetherAreThrough() {
        // One piece recorded of three sent: from the start it reads a third of the line's speed.
        var pace = after(41, 38);

        assertThat(pace.untilRenting(List.of(upload))).isEmpty();
    }

    @Test
    void aShortStretchAfterThemSaysNothing() {
        // The fifth was part sent before the anchor: over these six seconds it reads six times the line's speed.
        var pace = after(83, 38, 76, 76, 76, 82);

        assertThat(pace.untilRenting(List.of(upload))).isEmpty();
    }

    @Test
    void theWaitIsReadFromWhatArrivedAfterThem() {
        var pace = after(153, 38, 76, 76, 76, 114, 114, 114, 152, 152, 152);

        // 90 pieces left at 96 MiB in 76 s is 1,140 s, and renting opens 900 s before the end.
        assertThat(pace.untilRenting(List.of(upload))).contains(Duration.ofSeconds(240));
    }
}
