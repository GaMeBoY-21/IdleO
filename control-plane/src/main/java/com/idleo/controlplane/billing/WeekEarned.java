package com.idleo.controlplane.billing;

import java.time.LocalDate;
import java.util.UUID;

/**
 * An owner's machines earned something in a finished week, Monday to Sunday where the owner is (ADR 0026, ADR 0066).
 *
 * @param weekStart its Monday
 * @param netPaise what they earned, less what was given back: the same figure as the owner's Earnings
 * @param machines how many of their machines earned it
 */
public record WeekEarned(UUID ownerId, LocalDate weekStart, long netPaise, int machines) {}
