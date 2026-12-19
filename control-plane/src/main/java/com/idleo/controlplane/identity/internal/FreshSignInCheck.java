package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.FreshSignIn;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * A browser sign-in is fresh when it happened within the window, or when the person tapped one of their passkeys for it
 * within the window (ADR 0068): the tap is kept against this sign-in's {@code auth_time}, so it freshens this sign-in
 * and no other. An API key never is.
 */
@Component
class FreshSignInCheck implements FreshSignIn {

    /** How fresh a sign-in that makes an API key must be, as one that changes where payouts go. */
    static final Duration FOR_A_KEY = Duration.ofMinutes(10);

    private final Clock clock;
    private final JdbcClient jdbc;

    FreshSignInCheck(Clock clock, JdbcClient jdbc) {
        this.clock = clock;
        this.jdbc = jdbc;
    }

    /** Refuses with {@code fresh-sign-in-required} unless the sign-in is fresh enough to make an API key. */
    void requireForAKey(Authentication authentication) {
        if (!within(authentication, FOR_A_KEY)) {
            throw ApiProblem.of(
                    Problem.FRESH_SIGN_IN_REQUIRED,
                    "Sign in again: making an API key needs a sign-in in the last 10 minutes.");
        }
    }

    @Override
    public boolean within(Authentication authentication, Duration window) {
        if (!(authentication instanceof IdentityAuthenticationToken token)
                || token.key().isPresent()
                || !(token.getPrincipal() instanceof com.idleo.controlplane.identity.CurrentUser user)) {
            return false;
        }
        var now = Instant.now(clock);
        var signedIn = token.authTime().filter(at -> !at.isAfter(now.plusSeconds(60)));
        if (signedIn.isEmpty()) {
            return false;
        }
        if (!signedIn.get().isBefore(now.minus(window))) {
            return true;
        }
        return jdbc.sql("""
                        select exists (select 1 from identity.passkey_proofs
                                       where user_id = :user and signed_in_at = :signedIn and proved_at >= :since)
                        """)
                .param("user", user.id())
                .param("signedIn", Timestamp.from(signedIn.get()))
                .param("since", Timestamp.from(now.minus(window)))
                .query(Boolean.class)
                .single();
    }
}
