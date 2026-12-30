package com.idleo.controlplane.sessions.internal;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * Uploads (ADR 0019, ADR 0022).
 *
 * @param partSize each part's size but the last, which may be smaller; storage takes 5 MiB at the least
 * @param linkTtl how long a part's pre-signed link works
 * @param pendingTtl how long an upload may stay unfinished before it's aborted
 * @param readyTtl how long a finished upload is kept after a session last used it (or after it completed, if none
 *     has), and always while a session that hasn't ended uses it
 * @param maxUploadSize the largest upload, all its files together
 * @param maxFiles the most files in one upload
 * @param quota the most a renter may have in pending and ready uploads together
 * @param pieceSize each piece's size but each file's last, for an upload kept in pieces (ADR 0104)
 * @param rentWhenLeft renting opens when the rest of an upload should take no longer than this at the speed measured
 * @param stalledAfter nothing new reaching storage for this long, pieces still missing, is an upload that has stopped;
 *     longer on a line too slow to land a piece in that
 * @param preparingAtMost a session booked before its upload finished that still isn't running this long after ends
 */
@ConfigurationProperties("sessions.uploads")
@Validated
record UploadProperties(
        @NotNull DataSize partSize,
        @NotNull Duration linkTtl,
        @NotNull Duration pendingTtl,
        @NotNull Duration readyTtl,
        @NotNull DataSize maxUploadSize,
        @Positive int maxFiles,
        @NotNull DataSize quota,
        @NotNull DataSize pieceSize,
        @NotNull Duration rentWhenLeft,
        @NotNull Duration stalledAfter,
        @NotNull Duration preparingAtMost) {}
