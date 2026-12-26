package com.idleo.controlplane.identity;

import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The security log (ADR 0037): what happened to an account's access, with the address it came from. It is the only
 * place an IP address is kept, read only in the admin console, and deleted after {@code
 * legal.retention.security-events}. A module records through this port; the address is the current request's, when
 * there is one. Recorded in the caller's transaction when there is one.
 */
public interface SecurityLog {

    enum Kind {
        /** A new sign-in: an ID token with a newer {@code auth_time} than any before it. */
        SIGN_IN,
        /** A token or key that didn't verify; {@code detail} says how ({@code expired}, {@code invalid}). */
        SIGN_IN_FAILED,
        /** A valid token for an account that may not come in ({@code suspended}, {@code email_not_verified}). */
        SIGN_IN_REFUSED,
        API_KEY_CREATED,
        API_KEY_REVOKED,
        CLI_SIGN_IN_APPROVED,
        ADMIN_SESSION_STARTED,
        ADMIN_CODE_FAILED,
        /** The sign-in provider gave the account a new verified email. */
        EMAIL_CHANGED,
        /** Every sign-in before now ended: by the person ({@code self}) or an admin ({@code admin}). */
        SIGNED_OUT_EVERYWHERE,
        EXPORT_REQUESTED,
        DELETION_REQUESTED,
        DELETION_CONFIRMED,
        DELETION_CANCELLED,
        /** A way in (ADR 0068) was linked to the account; {@code detail} says which: google, email, phone or password. */
        WAY_IN_ADDED,
        /**
         * A way in was removed; {@code detail} says which, with {@code unasked} when no fresh sign-in asked for it, or
         * {@code phone_number_check} for a number a recycled-number check took off.
         */
        WAY_IN_REMOVED,
        /** The email, the number or the password changed; {@code detail} says which. */
        WAY_IN_CHANGED,
        /** A phone sign-in reached an account unused for long: {@code email} or {@code support} must clear it. */
        NUMBER_CHECK_STARTED,
        /** It was cleared: by a sign-in with a code sent to the account's email ({@code email}) or by support ({@code support}). */
        NUMBER_CHECK_CLEARED,
        /**
         * Support found the number isn't the account's: every sign-in ended, the number came off the account, and phone
         * sign-ins are refused.
         */
        NUMBER_CHECK_REFUSED,
        PASSKEY_ADDED,
        PASSKEY_REMOVED,
        /** A passkey tap stood in for signing in again, before something that needs a fresh sign-in. */
        PASSKEY_USED,
        /** An empty account was closed so its email or number could move to the person's other account. */
        ACCOUNT_MOVED,
        /** The account chose its first username, or a new one after Trust & Safety reset it (ADR 0077). */
        USERNAME_CHOSEN,
        /** The person changed their username; the old one is retired for good. */
        USERNAME_CHANGED,
        /** Trust & Safety reset the username: the account chooses a new one at its next request. */
        USERNAME_RESET;

        public String code() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Records {@code kind} for {@code userId} (null when no account can be tied to it); {@code detail} a short code. */
    void record(Kind kind, @Nullable UUID userId, @Nullable String detail);

    default void record(Kind kind, UUID userId) {
        record(kind, userId, null);
    }
}
