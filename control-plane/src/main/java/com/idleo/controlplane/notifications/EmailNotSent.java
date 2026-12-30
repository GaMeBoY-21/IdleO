package com.idleo.controlplane.notifications;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** An email that didn't go, and why, for a caller that keeps its own record of what it owes (ADR 0105). */
public class EmailNotSent extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Why it didn't go. */
    public enum Why {
        /** The mail server didn't take it: try again. */
        REFUSED,
        /** The address bounced for good, or reported us as spam: trying again won't help. */
        BOUNCED,
        /** The day's share for this kind of email is used: try again from {@link #notBefore()}. */
        HELD
    }

    private final Why why;
    private final transient @Nullable Instant notBefore;

    public EmailNotSent(Why why, @Nullable Instant notBefore, @Nullable Throwable cause) {
        super("The email didn't go: " + why, cause);
        this.why = why;
        this.notBefore = notBefore;
    }

    public Why why() {
        return why;
    }

    /** When to try again, for {@link Why#HELD}. */
    public @Nullable Instant notBefore() {
        return notBefore;
    }
}
