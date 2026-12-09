package com.idleo.controlplane.identity;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Proof that the person signed in to another account just now (ADR 0068): its ID token, checked as every ID token is
 * (signature, issuer, audience, times, provider), from a sign-in within {@code within}. It never makes an account; an
 * unknown, erased or held account proves nothing. Used when an email or number moves off an empty account, where the
 * person must prove both.
 */
public interface SignInProofs {

    /** The account the token signed in to, when it's a valid token from a sign-in that recent. */
    Optional<UUID> accountOf(String idToken, Duration within);
}
