package com.idleo.controlplane.identity;

import java.util.UUID;

/**
 * Email before money (ADR 0068): an account made by phone may sign up, look around and spend free credit, but before its
 * first top-up or its payout details it adds and verifies an email, once, because receipts, GST invoices, security
 * notices and account recovery go to it. A phone sign-in that support must check (a recycled number with no email to ask)
 * holds both, and any change to the ways in, too. Asked by billing and payouts at the moment money would move.
 */
public interface AccountReadiness {

    /**
     * Throws 403 {@code email-required} for an account without a verified email, and 403 {@code account-check-required}
     * while support must check it.
     */
    void requireForMoney(UUID userId);

    /** Throws 403 {@code account-check-required} while support must check the account: its ways in wait too. */
    void requireForWaysIn(UUID userId);
}
