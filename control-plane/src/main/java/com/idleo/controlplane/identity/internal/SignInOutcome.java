package com.idleo.controlplane.identity.internal;

import java.util.UUID;

/** Who a verified ID token belongs to. {@code identityId} is our row for its issuer and subject. */
sealed interface SignInOutcome {

    record Active(UUID userId, UUID identityId) implements SignInOutcome {}

    record Waiting(UUID userId, UUID identityId) implements SignInOutcome {}

    /** Suspended or banned: signed in, but limited to a few of its own calls (ADR 0038). */
    record Held(UUID userId, UUID identityId) implements SignInOutcome {}

    /** A token from a sign-in before the account signed out everywhere: refused, to sign in again. */
    record SignedOut(UUID userId) implements SignInOutcome {}

    /** Erased: nothing can sign in as it. */
    record Suspended(UUID userId) implements SignInOutcome {}

    /** Neither a verified email nor a number the provider proved: no account is made. */
    record EmailNotVerified() implements SignInOutcome {}

    /** A phone sign-in that must sign in once with the account's email first (ADR 0068, {@link NumberChecks}). */
    record NumberCheck(UUID userId, String maskedEmail) implements SignInOutcome {}

    /** A phone sign-in to an account support found the number isn't (ADR 0068, {@link NumberChecks#refuse}). */
    record NumberRefused(UUID userId) implements SignInOutcome {}

    /**
     * A sign-in, while support checks the account (ADR 0068, {@link NumberChecks}), by a way in it didn't have before: one
     * linked at the provider while the number's new holder had it.
     */
    record CheckHeld(UUID userId) implements SignInOutcome {}

    /** Someone new, while sign-ups are paused (ADR 0056): nothing is created. */
    record SignupsPaused(String message) implements SignInOutcome {}
}
