package com.idleo.controlplane.identity;

import com.idleo.controlplane.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * A port the identity module declares and the billing module implements (ADR 0083): the free credit an invite brings.
 * Billing already depends on identity, so this keeps the dependency one way. Every call joins the caller's transaction.
 */
public interface InviteCredits {

    /**
     * Counts {@code credit} against what the admin may give without another's approval, from now until the invite lapses at
     * {@code until}, is cancelled, or a day after it's given.
     *
     * @throws Refused when it's above one grant's limit or the admin's room: nothing changed
     */
    void keepRoom(UUID inviteId, UUID adminId, Money credit, Instant until);

    /** The invite was cancelled: its room is the admin's again. */
    void giveBackRoom(UUID inviteId);

    /**
     * Gives the invite's credit to who used it, once for an invite however often it's called.
     *
     * @throws RuntimeException when it can't be given now ({@link Refused} says why): nothing changed
     */
    void give(UUID inviteId, UUID userId, String reason, AuditTrail.Actor actor);

    /** The credit was refused, and its message says why in words an admin can read. */
    final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public Refused(String message) {
            super(message);
        }
    }
}
