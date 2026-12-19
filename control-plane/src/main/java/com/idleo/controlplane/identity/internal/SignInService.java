package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.identity.SecurityLog;
import java.sql.Array;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Finds the user behind a verified (issuer, subject), creating the user on first sign-in.
 *
 * <ul>
 *   <li>Two first requests at once still make one user. The unique (issuer, subject) constraint
 *       decides; the loser's transaction rolls back and it re-reads the winner's row.
 *   <li>A new account needs a verified email, or a phone number the provider proved by SMS in this sign-in (ADR 0068).
 *   <li>A new (issuer, subject) is never linked to an existing user by email; that's how accounts get
 *       taken over. Ways in are linked at the provider, by the person proving each one while signed in, so one provider
 *       user, one (issuer, subject), holds them all (ADR 0068).
 *   <li>While access is by invitation ({@code identity.invite-only}) a new user is {@code waiting}, until an
 *       invite code activates them.
 *   <li>{@code last_sign_in_at} is written at most once a minute per identity, so requests aren't
 *       writes.
 *   <li>A token whose {@code auth_time} is newer than any before it for this identity is a new sign-in: it goes in
 *       the security log (ADR 0037), once, and the person is told when it's from a new device ({@link NewDevices}). A
 *       phone sign-in to an account unused for long is checked once, in case the number was given to someone new
 *       ({@link NumberChecks}).
 *   <li>The provider's verified email, number and ways in are the account's ({@link WayInFollower}), read only from a
 *       token issued after the last one they were read from.
 *   <li>Once the account signed out everywhere, a token from a sign-in before then ({@code auth_time}, which a
 *       refreshed token keeps) is refused, however fresh the token itself: only signing in again comes back in.
 * </ul>
 */
@Service
class SignInService {

    static final Duration SIGN_IN_TOUCH_INTERVAL = Duration.ofMinutes(1);

    private final JdbcClient jdbc;
    private final UserRepository users;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final IdentityProperties properties;
    private final SecurityLog security;
    private final Flags flags;
    private final NewDevices devices;
    private final WayInFollower follower;
    private final NumberChecks numberChecks;

    SignInService(
            JdbcClient jdbc,
            UserRepository users,
            TransactionTemplate transactions,
            IdGenerator ids,
            Clock clock,
            IdentityProperties properties,
            SecurityLog security,
            Flags flags,
            NewDevices devices,
            WayInFollower follower,
            NumberChecks numberChecks) {
        this.devices = devices;
        this.flags = flags;
        this.properties = properties;
        this.security = security;
        this.jdbc = jdbc;
        this.users = users;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.follower = follower;
        this.numberChecks = numberChecks;
    }

    SignInOutcome signIn(SignInClaims claims) {
        var existing = find(claims);
        if (existing.isPresent()) {
            var identity = existing.get();
            if (signedOut(identity, claims)) {
                return new SignInOutcome.SignedOut(identity.userId());
            }
            if (NumberChecks.REFUSED.equals(identity.numberCheck()) && WaysIn.PHONE.equals(claims.provider())) {
                return new SignInOutcome.NumberRefused(identity.userId());
            }
            touch(identity);
            var started = signedIn(identity, claims);
            var check = started != null ? started : identity.numberCheck();
            if (NumberChecks.EMAIL.equals(check)) {
                var standing = numberChecks.standing(identity.userId(), claims);
                if (standing.isPresent()) {
                    return new SignInOutcome.NumberCheck(identity.userId(), standing.get());
                }
                check = null;
            }
            if (check != null && !wayItHad(identity.known(), claims)) {
                // A way in linked at the provider while the number's new holder had it: refused until support decides.
                return new SignInOutcome.CheckHeld(identity.userId());
            }
            // While a check stands, what the provider says the account has may be the number's new holder's doing.
            if (check == null && identity.status() != UserStatus.ERASED) {
                follower.follow(identity.userId(), identity.known(), claims);
            }
            return outcome(identity);
        }
        if (!claims.mayStartAnAccount()) {
            return new SignInOutcome.EmailNotVerified();
        }
        var paused = flags.pause(Flag.SIGNUPS);
        if (paused.isPresent()) {
            // Sign-ups are paused (ADR 0056): no new account; everyone who has one signs in as usual.
            return new SignInOutcome.SignupsPaused(paused.get().message());
        }
        var created = create(claims);
        if (created.isPresent()) {
            var identity = created.get();
            return properties.inviteOnly()
                    ? new SignInOutcome.Waiting(identity.userId(), identity.identityId())
                    : new SignInOutcome.Active(identity.userId(), identity.identityId());
        }
        // Another request created this identity first; use theirs.
        return outcome(find(claims).orElseThrow(() -> new IllegalStateException("identity vanished after conflict")));
    }

    private record Created(UUID userId, UUID identityId) {}

    private Optional<Created> create(SignInClaims claims) {
        return transactions.execute(status -> {
            var now = Instant.now(clock);
            var userId = ids.newId();
            var identityId = ids.newId();
            var newStatus = properties.inviteOnly() ? UserStatus.WAITING : UserStatus.ACTIVE;
            var verified = claims.emailVerified()
                    && claims.email() != null
                    && !claims.email().isBlank();
            users.save(User.newUser(
                    userId, newStatus, verified ? claims.email() : null, verified, claims.displayName(), now));
            int inserted = jdbc.sql("""
                            insert into identity.external_identities
                                (id, user_id, issuer, subject, created_at, last_sign_in_at, signed_in_at)
                            values (:id, :userId, :issuer, :subject, :now, :now, :signedInAt)
                            on conflict (issuer, subject) do nothing
                            """)
                    .param("id", identityId)
                    .param("userId", userId)
                    .param("issuer", claims.issuer())
                    .param("subject", claims.subject())
                    .param("now", java.sql.Timestamp.from(now))
                    .param("signedInAt", claims.authTime() == null ? null : java.sql.Timestamp.from(claims.authTime()))
                    .update();
            if (inserted == 0) {
                status.setRollbackOnly();
                return Optional.<Created>empty();
            }
            follower.first(userId, claims);
            security.record(SecurityLog.Kind.SIGN_IN, userId, claims.phoneProven() ? "first_phone" : "first");
            return Optional.of(new Created(userId, identityId));
        });
    }

    private Optional<KnownIdentity> find(SignInClaims claims) {
        return jdbc.sql("""
                        select e.id, e.user_id, e.last_sign_in_at, e.signed_in_at, u.status, u.email,
                            u.email_verified, u.tokens_valid_after, u.phone_number, u.ways_in, u.ways_in_seen_at,
                            u.number_check
                        from identity.external_identities e
                        join identity.users u on u.id = e.user_id
                        where e.issuer = :issuer and e.subject = :subject
                        """)
                .param("issuer", claims.issuer())
                .param("subject", claims.subject())
                .query((rs, row) -> new KnownIdentity(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getTimestamp("last_sign_in_at").toInstant(),
                        instant(rs.getTimestamp("signed_in_at")),
                        UserStatus.fromDb(rs.getString("status")),
                        instant(rs.getTimestamp("tokens_valid_after")),
                        new WayInFollower.Known(
                                rs.getBoolean("email_verified") ? rs.getString("email") : null,
                                rs.getString("phone_number"),
                                ways(rs.getArray("ways_in")),
                                instant(rs.getTimestamp("ways_in_seen_at"))),
                        rs.getString("number_check")))
                .optional();
    }

    private static Set<WaysIn.Way> ways(@Nullable Array array) throws SQLException {
        return WaysIn.fromCodes(array == null ? null : (String[]) array.getArray());
    }

    /**
     * Whether this sign-in was by a way in the account had when it was last followed; any way, for an account whose ways in
     * were never read.
     */
    static boolean wayItHad(WayInFollower.Known known, SignInClaims claims) {
        if (known.seenAt() == null) {
            return true;
        }
        var way = switch (claims.provider()) {
            case WaysIn.GOOGLE -> WaysIn.Way.GOOGLE;
            case WaysIn.EMAIL_LINK -> WaysIn.Way.EMAIL;
            case WaysIn.PHONE -> WaysIn.Way.PHONE;
            default -> null;
        };
        return way != null && known.ways().contains(way);
    }

    /** A sign-in from before the account signed out everywhere, or one that doesn't say when it was. */
    private static boolean signedOut(KnownIdentity identity, SignInClaims claims) {
        return endedBy(identity.tokensValidAfter(), claims.authTime());
    }

    /**
     * Whether "sessions valid after" ends a sign-in at {@code authTime}: one from before it, or one that doesn't say when
     * it was. The line itself is kept: a sign-in at that very second is the one that set it, and carries on.
     */
    static boolean endedBy(@Nullable Instant validAfter, @Nullable Instant authTime) {
        return validAfter != null && (authTime == null || authTime.isBefore(validAfter));
    }

    private static @Nullable Instant instant(java.sql.@Nullable Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    /**
     * A newer {@code auth_time} than this identity has had: recorded once, whichever request sees it first. A phone sign-in
     * may start the recycled-number check, judged by when the account was last used, before this request touched it: the
     * check it started, if it did.
     */
    private @Nullable String signedIn(KnownIdentity identity, SignInClaims claims) {
        var authTime = claims.authTime();
        if (authTime == null || (identity.signedInAt() != null && !authTime.isAfter(identity.signedInAt()))) {
            return null;
        }
        return transactions.execute(status -> {
            int updated = jdbc.sql("""
                            update identity.external_identities set signed_in_at = :authTime
                            where id = :id and (signed_in_at is null or signed_in_at < :authTime)
                            """)
                    .param("authTime", java.sql.Timestamp.from(authTime))
                    .param("id", identity.id())
                    .update();
            if (updated == 1) {
                devices.signedIn(identity.userId());
                if (identity.status() != UserStatus.ERASED) {
                    return numberChecks.afterSignIn(identity.userId(), identity.lastSignInAt(), claims);
                }
            }
            return null;
        });
    }

    private void touch(KnownIdentity identity) {
        var now = Instant.now(clock);
        var cutoff = now.minus(SIGN_IN_TOUCH_INTERVAL);
        if (identity.lastSignInAt().isAfter(cutoff)) {
            return;
        }
        jdbc.sql("""
                        update identity.external_identities set last_sign_in_at = :now
                        where id = :id and last_sign_in_at <= :cutoff
                        """)
                .param("now", java.sql.Timestamp.from(now))
                .param("cutoff", java.sql.Timestamp.from(cutoff))
                .param("id", identity.id())
                .update();
    }

    private static SignInOutcome outcome(KnownIdentity identity) {
        return switch (identity.status()) {
            case WAITING -> new SignInOutcome.Waiting(identity.userId(), identity.id());
            case ACTIVE -> new SignInOutcome.Active(identity.userId(), identity.id());
            case SUSPENDED, BANNED -> new SignInOutcome.Held(identity.userId(), identity.id());
            case ERASED -> new SignInOutcome.Suspended(identity.userId());
        };
    }

    private record KnownIdentity(
            UUID id,
            UUID userId,
            Instant lastSignInAt,
            @Nullable Instant signedInAt,
            UserStatus status,
            @Nullable Instant tokensValidAfter,
            WayInFollower.Known known,
            @Nullable String numberCheck) {}
}
