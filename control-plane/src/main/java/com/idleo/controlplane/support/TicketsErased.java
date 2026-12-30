package com.idleo.controlplane.support;

import java.util.List;
import java.util.UUID;

/** These tickets have been deleted, by retention: what others keep about them goes too. */
public record TicketsErased(List<UUID> tickets) {}
