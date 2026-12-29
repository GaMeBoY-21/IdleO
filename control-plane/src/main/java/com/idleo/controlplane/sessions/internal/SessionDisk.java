package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.sessions.Template;

/**
 * The disk a session needs, in MiB. {@link #scratchMb} is the disk its job is given: every uploaded input staged on it,
 * and the template's scratch space. {@link #neededMb} is what its host must have free: that, a renter's own image as
 * downloaded and unpacked (ADR 0042), and a 10% margin (ADR 0022); the scheduler offers a session only to a host that
 * reported at least this much.
 */
final class SessionDisk {

    private static final long MIB = 1024L * 1024;

    private SessionDisk() {}

    /**
     * The size of the job's disk: its spec's {@code scratch_mb}. The inputs are on the same disk as the scratch space
     * the template promises, so they're added to it (ADR 0097).
     */
    static int scratchMb(Template template, long uploadBytes) {
        return capped(Math.ceilDiv(uploadBytes, MIB) + template.scratchMb());
    }

    /** {@code inputBytes} is everything the session brings to the host: its uploads, and its own image's two sizes. */
    static int neededMb(Template template, long inputBytes) {
        return capped(Math.ceilDiv(scratchMb(template, inputBytes) * 11L, 10));
    }

    private static int capped(long mb) {
        return Math.toIntExact(Math.min(Integer.MAX_VALUE, mb));
    }
}
