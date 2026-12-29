package com.idleo.controlplane.billing;

import java.util.Optional;

/**
 * The lock on real money (ADR 0099). A module holding live keys asks before it moves money with them; with test keys
 * nothing is asked, since no money moves.
 */
@FunctionalInterface
public interface LiveMoney {

    /** Which way the money goes: in from renters, or out to hosts. */
    enum Way {
        PAYMENTS,
        PAYOUTS
    }

    /** Why real money can't move this way yet, naming the approvals not on record; empty once all are. */
    Optional<String> missing(Way way);
}
