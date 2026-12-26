package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.FreshSignIn;
import com.idleo.controlplane.identity.SecurityLog;
import com.idleo.controlplane.identity.WayInChanged;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The account's password (ADR 0084), of which we know only when it was chosen: it goes from the browser to the sign-in
 * provider and never comes here. The browser sets it there and says so ({@link #chosen}); we take it off there ourselves
 * ({@link #remove}). Either needs a fresh sign-in, ends every other sign-in and tells the person. A code to the email always
 * lets them back in without it.
 */
@Service
class Passwords {

    static final String WAY = "password";

    /** An account this new is still being made: its first password is part of signing up, and nobody needs telling. */
    private static final Duration SIGNING_UP = Duration.ofMinutes(30);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final FreshSignIn fresh;
    private final NumberChecks numberChecks;
    private final SignOuts signOuts;
    private final SecurityLog security;
    private final EmailCodes codes;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;

    Passwords(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            FreshSignIn fresh,
            NumberChecks numberChecks,
            SignOuts signOuts,
            SecurityLog security,
            EmailCodes codes,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.fresh = fresh;
        this.numberChecks = numberChecks;
        this.signOuts = signOuts;
        this.security = security;
        this.codes = codes;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    private record Account(@Nullable String email, @Nullable Instant passwordSetAt, Instant createdAt) {}

    private Account account(UUID userId) {
        return jdbc.sql("""
                        select case when email_verified then email end as email, password_set_at, created_at
                        from identity.users where id = :id for update
                        """)
                .param("id", userId)
                .query((rs, n) -> new Account(
                        rs.getString("email"),
                        rs.getTimestamp("password_set_at") == null
                                ? null
                                : rs.getTimestamp("password_set_at").toInstant(),
                        rs.getTimestamp("created_at").toInstant()))
                .single();
    }

    /** The browser has just set a password at the provider. */
    void chosen(UUID userId, Authentication authentication) {
        allow(userId, authentication);
        transactions.executeWithoutResult(status -> {
            var now = Instant.now(clock);
            var account = account(userId);
            if (account.email() == null) {
                throw ApiProblem.of(
                        Problem.EMAIL_REQUIRED, "A password goes with a verified email. Add your email first.");
            }
            mark(userId, now, now);
            var first = account.passwordSetAt() == null;
            security.record(first ? SecurityLog.Kind.WAY_IN_ADDED : SecurityLog.Kind.WAY_IN_CHANGED, userId, WAY);
            if (!first || account.createdAt().isBefore(now.minus(SIGNING_UP))) {
                tell(userId, authentication, first ? "added" : "changed", now);
            }
        });
    }

    /** Takes the password off, here now and at the provider once this commits. Without one, nothing changes. */
    void remove(UUID userId, Authentication authentication) {
        allow(userId, authentication);
        transactions.executeWithoutResult(status -> {
            if (account(userId).passwordSetAt() == null) {
                return;
            }
            var now = Instant.now(clock);
            mark(userId, null, now);
            security.record(SecurityLog.Kind.WAY_IN_REMOVED, userId, WAY);
            tell(userId, authentication, "removed", now);
            events.publishEvent(new PasswordRemoved(userId));
        });
    }

    /** Whether the account has a password now. */
    boolean set(UUID userId) {
        return jdbc.sql("select password_set_at is not null from identity.users where id = :id")
                .param("id", userId)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    private void allow(UUID userId, Authentication authentication) {
        if (numberChecks.heldForSupport(userId)) {
            throw ApiProblem.of(
                    Problem.ACCOUNT_CHECK_REQUIRED, "Support has to check the account before its ways in change.");
        }
        if (!fresh.within(authentication, UserPasskeyController.FRESH)) {
            throw ApiProblem.of(
                    Problem.FRESH_SIGN_IN_REQUIRED,
                    "Sign in again or use your passkey, then try this within 10 minutes.");
        }
    }

    private void mark(UUID userId, @Nullable Instant setAt, Instant now) {
        jdbc.sql("""
                        update identity.users set password_set_at = :at, updated_at = :now, version = version + 1
                        where id = :id
                        """)
                .param("at", setAt == null ? null : Timestamp.from(setAt))
                .param("now", Timestamp.from(now))
                .param("id", userId)
                .update();
    }

    /** Every other sign-in ends, and the person is told. */
    private void tell(UUID userId, Authentication authentication, String change, Instant now) {
        var authTime = authentication instanceof IdentityAuthenticationToken token
                ? token.authTime().orElse(null)
                : null;
        signOuts.elsewhere(userId, authTime, "password_" + change);
        events.publishEvent(new WayInChanged(userId, ids.newId(), WAY, change, now));
    }

    /**
     * Whether this sign-in may have been by the password: the provider's name for it is the one a link shares, the account
     * has a password, and no code of ours was confirmed for it. Where a password isn't enough (the console), it's refused.
     */
    boolean mayHaveSignedIn(IdentityAuthenticationToken token, UUID userId) {
        if (!token.signInMethods().contains(WaysIn.EMAIL_METHOD)) {
            return false;
        }
        var account = jdbc.sql("select email, password_set_at from identity.users where id = :id")
                .param("id", userId)
                .query((rs, n) -> new Account(
                        rs.getString("email"),
                        rs.getTimestamp("password_set_at") == null
                                ? null
                                : rs.getTimestamp("password_set_at").toInstant(),
                        Instant.EPOCH))
                .single();
        if (account.passwordSetAt() == null || account.email() == null) {
            return false;
        }
        return token.authTime()
                .map(at -> !codes.proved(account.email(), at, Instant.EPOCH))
                .orElse(true);
    }
}
