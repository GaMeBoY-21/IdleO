package com.idleo.controlplane.identity;

import com.idleo.controlplane.Money;
import java.util.Map;
import java.util.UUID;

/** What each of a person's API keys has spent this month (ADR 0088), as the sessions module counts it for their limits. */
public interface KeySpending {

    /** By key; one that booked nothing this month isn't in the map. */
    Map<UUID, Money> thisMonth(UUID userId);
}
