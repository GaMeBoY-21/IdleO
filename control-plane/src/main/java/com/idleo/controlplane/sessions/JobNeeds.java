package com.idleo.controlplane.sessions;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** What each kind of job needs before its renter has brought anything, for the list of GPUs (ADR 0087). */
public interface JobNeeds {

    /** @param image the image it runs, pinned by digest; null when it runs the renter's own */
    record Job(String templateId, @Nullable String image, GpuNeeds needs) {}

    /** Every template a renter can book, in the catalog's order. */
    List<Job> all();
}
