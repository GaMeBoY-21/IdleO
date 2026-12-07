package com.idleo.controlplane;

import java.util.UUID;

/**
 * Screening people we pay against the sanctions lists (ADR 0066): OFAC's SDN list, the UN Security Council's and the EU's.
 * A name on a list holds the person's payouts and hosting until an admin has looked; it never suspends or bans anyone by
 * itself, since names are shared. The markets module implements it.
 */
public interface SanctionsScreening {

    /** Compares the name with the lists and keeps any match for an admin, once; safe to call whenever a name is given. */
    void screen(UUID userId, String name);

    /** Whether a match waits for an admin, or one was confirmed: no payout, and no new host. */
    boolean held(UUID userId);
}
