package com.idleo.controlplane.messaging;

import java.util.Set;
import java.util.UUID;

/** Who has blocked whom (ADR 0078), for the list of GPUs: neither side of a block sees or gets the other's laptops. */
public interface Blocks {

    /** Everyone this person has blocked or who has blocked them, whichever of them was the renter. */
    Set<UUID> of(UUID userId);
}
