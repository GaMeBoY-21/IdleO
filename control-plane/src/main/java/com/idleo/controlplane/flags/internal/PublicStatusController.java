package com.idleo.controlplane.flags.internal;

import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What's paused, for the app's banner and the website's status line (ADR 0056), with no sign-in and limited per address
 * like every signed-out call. Never an admin's reason: only what the flag itself says to everyone.
 */
@RestController
class PublicStatusController {

    private static final CacheControl TEN_SECONDS =
            CacheControl.maxAge(Duration.ofSeconds(10)).cachePublic();

    private final FlagStore flags;

    PublicStatusController(FlagStore flags) {
        this.flags = flags;
    }

    /**
     * One paused part.
     *
     * @param flag its key, such as {@code bookings.new}
     * @param what what's paused, such as "Bookings are paused": with {@code until}, what a client that knows its reader's time
     *     zone says
     * @param message what to tell people, such as "Bookings are paused: …"
     * @param until when it's expected back, if known
     */
    record Paused(
            String flag,
            String what,
            String message,
            @Nullable Instant until) {}

    /**
     * @param maintenance the app is read-only now
     * @param paused everything paused, maintenance included, in the flags' order, but what's held
     * @param held the keys of what stays paused until a provider's keys are set, while a country is open on free credit
     *     ({@code topups}) or with payouts off ({@code payouts.send}): not a pause to warn about, but how things are for
     *     now, which the screens it touches say themselves
     */
    record PublicStatus(boolean maintenance, List<Paused> paused, List<String> held) {}

    @GetMapping("/v1/public/status")
    ResponseEntity<PublicStatus> status() {
        var pauses = Arrays.stream(Flag.values())
                .flatMap(flag -> flags.pause(flag).stream())
                .toList();
        var held = pauses.stream().map(Flags.Pause::flag).filter(this::held).toList();
        var paused = pauses.stream()
                .filter(pause -> !held.contains(pause.flag()))
                .map(pause -> new Paused(pause.flag().key(), pause.flag().pausedText(), pause.message(), pause.until()))
                .toList();
        return ResponseEntity.ok()
                .cacheControl(TEN_SECONDS)
                .body(new PublicStatus(
                        flags.paused(Flag.MAINTENANCE),
                        paused,
                        held.stream().map(Flag::key).toList()));
    }

    /** Whether it's held until a provider's keys are set; when that can't be read, it's a pause like any other. */
    private boolean held(Flag flag) {
        try {
            return flags.held(flag).isPresent();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
