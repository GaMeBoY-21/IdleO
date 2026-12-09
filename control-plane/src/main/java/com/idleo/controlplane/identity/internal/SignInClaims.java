package com.idleo.controlplane.identity.internal;

import java.time.Instant;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What sign-in needs from a verified ID token. Never leaves the identity module. {@code authTime} is when the person
 * last signed in at the provider (the token's {@code auth_time}), not when the token was issued ({@code issuedAt}).
 *
 * @param provider how this sign-in happened: {@code firebase.sign_in_provider}, one of {@link WaysIn#PROVIDERS}
 * @param phoneNumber the number the provider proved, in E.164 ({@code phone_number}); never from a request body
 * @param waysIn what the provider says the account can sign in with ({@code firebase.identities}, ADR 0068)
 */
record SignInClaims(
        String issuer,
        String subject,
        @Nullable String email,
        boolean emailVerified,
        @Nullable String displayName,
        @Nullable Instant authTime,
        @Nullable Instant issuedAt,
        String provider,
        @Nullable String phoneNumber,
        Set<WaysIn.Way> waysIn) {

    /** Proven by the provider in this very sign-in: an SMS code to this number. */
    boolean phoneProven() {
        return WaysIn.PHONE.equals(provider) && phoneNumber != null && WaysIn.isE164(phoneNumber);
    }

    /** May this make a new account (ADR 0068): a verified email, or a number the provider proved by SMS. */
    boolean mayStartAnAccount() {
        return (emailVerified && email != null && !email.isBlank()) || phoneProven();
    }
}
