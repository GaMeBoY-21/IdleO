package com.idleo.controlplane.identity;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What an API key can be given (ADR 0088). Each call a key may make names one with {@link NeedsKeyScope}; what no key
 * may do, whatever it was given, is {@link BrowserSignInOnly}.
 */
public enum KeyScope {
    /** GPUs, prices and templates, and the person's own laptops. */
    GPU_READ("gpu:read"),
    /** Pausing, resuming, renaming and testing the person's own laptops: never pricing or linking one. */
    GPU_WRITE("gpu:write"),
    /** Sessions with their logs, reports and ratings, and the notifications about them. */
    SESSION_READ("session:read"),
    /** Booking, stopping and rating sessions: this spends credit. */
    SESSION_WRITE("session:write"),
    /** Uploads, and what sessions made. */
    FILES_READ("files:read"),
    FILES_WRITE("files:write"),
    /** Credit, usage, invoices and earnings. */
    BILLING_READ("billing:read"),
    IMAGES_READ("images:read"),
    IMAGES_WRITE("images:write"),
    /** Reading and writing messages with the people one rents with, and with us. */
    MESSAGES("messages");

    private final String code;

    KeyScope(String code) {
        this.code = code;
    }

    /** As a key's list, the contract and the CLI write it. */
    public String code() {
        return code;
    }

    /** Empty for a word that's no scope. */
    public static Optional<KeyScope> of(@Nullable String code) {
        return EnumSet.allOf(KeyScope.class).stream()
                .filter(scope -> scope.code.equals(code))
                .findFirst();
    }

    /**
     * What a {@code full} key has always been able to do, written out so that a scope added later is never given to a key made
     * before it.
     */
    public static final Set<KeyScope> FULL = Set.of(
            GPU_READ,
            GPU_WRITE,
            SESSION_READ,
            SESSION_WRITE,
            FILES_READ,
            FILES_WRITE,
            BILLING_READ,
            IMAGES_READ,
            IMAGES_WRITE,
            MESSAGES);
}
