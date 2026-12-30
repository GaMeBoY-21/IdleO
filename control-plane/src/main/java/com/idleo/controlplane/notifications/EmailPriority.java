package com.idleo.controlplane.notifications;

/**
 * How much an email matters when the day's emails run short (ADR 0105). The provider's plan has a daily limit, and
 * sending by itself must never use it up: what's about money, safety or an account is never held back, and the rest
 * leaves it a share.
 */
public enum EmailPriority {
    /** Money, safety and accounts: always sent. */
    ESSENTIAL,
    /** Held until tomorrow once the day's ordinary share is used. */
    ORDINARY,
    /** The first to wait: acknowledgements and reminders. */
    CAN_WAIT
}
