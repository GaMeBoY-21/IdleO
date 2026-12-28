package com.idleo.controlplane.metering;

import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What metering made of a session's minutes, for the trust module to lay beside what storage saw (ADR 0093). Read-only, and one
 * way: nothing about evidence comes back into metering.
 */
public interface ChargedMinutes {

    /**
     * One attempt's minutes.
     *
     * @param reported how many the laptop's app reported
     * @param charged how many the renter paid for and wasn't given back
     * @param idle how many of the charged ones the app reported at no GPU use at all
     * @param avgUtilPct the GPU use it reported, on average; null when it reported none
     */
    record Attempt(
            int attempt,
            int reported,
            int charged,
            int idle,
            @Nullable Integer avgUtilPct) {}

    /** By attempt, first first; an attempt with no minute isn't in it. */
    List<Attempt> of(UUID sessionId);
}
