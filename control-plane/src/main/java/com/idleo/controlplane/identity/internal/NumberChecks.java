package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.PersonalDataMask;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.SecurityLog;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Recycled numbers (ADR 0068). Carriers give a number nobody uses to someone new, who could then sign in by SMS to the
 * account it belonged to. So a phone sign-in to an account unused for {@code identity.phone.recheck-unused-for} (90 days)
 * is checked once:
 *
 * <ul>
 *   <li>with a verified email ({@code email}): nothing is open to the phone sign-in until the person signs in once by a
 *       link to that email. That sign-in clears it and ends every sign-in before it, the phone's too. Nothing else does:
 *       whoever holds the number holds the provider's account too, so they could link their own Google account to it, or
 *       change its email there, and a token's email is the provider account's, not the Google account's;
 *   <li>without one ({@code support}): the phone sign-in carries on, but top-ups, payouts and changes to the ways in are
 *       held until support clears it, audited.
 * </ul>
 *
 * <p>Support decides a held account from the console's queue: cleared, the number is the account's and everything carries
 * on; refused ({@code refused}), it isn't, so every sign-in ends and no phone sign-in reaches the account until support
 * clears it or the account's number is removed or changed, while its other ways in still sign in. Each is audited and in
 * the security log.
 *
 * "Unused" is the latest of the account's sign-ins' last requests and its API keys' last use, before this sign-in. This is
 * the only step added to anyone's sign-in, and only in this rare case.
 */
@Component
class NumberChecks {

    static final String EMAIL = "email";
    static final String SUPPORT = "support";
    static final String REFUSED = "refused";

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final SecurityLog security;
    private final SignOuts signOuts;
    private final ApiKeyStore apiKeys;
    private final AuditTrail audit;
    private final IdentityProperties properties;
    private final Clock clock;

    NumberChecks(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            SecurityLog security,
            SignOuts signOuts,
            ApiKeyStore apiKeys,
            AuditTrail audit,
            IdentityProperties properties,
            Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.security = security;
        this.signOuts = signOuts;
        this.apiKeys = apiKeys;
        this.audit = audit;
        this.properties = properties;
        this.clock = clock;
    }

    /** The check a sign-in starts, if any: only by phone, only after the account went unused that long. */
    static Optional<String> needed(
            String provider, Instant lastUsed, Instant now, Duration unusedFor, boolean hasEmail) {
        if (!WaysIn.PHONE.equals(provider) || lastUsed.plus(unusedFor).isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(hasEmail ? EMAIL : SUPPORT);
    }

    /** A new sign-in, in the caller's transaction: starts the check when it's needed and none is open; whether it did. */
    boolean afterSignIn(UUID userId, Instant lastSignInAt, SignInClaims claims) {
        if (!WaysIn.PHONE.equals(claims.provider())) {
            return false;
        }
        var row = jdbc.sql("""
                        select (u.email is not null and u.email_verified) as has_email,
                            greatest(:last, (select max(e.last_sign_in_at) from identity.external_identities e
                                             where e.user_id = u.id and e.signed_in_at < :authTime),
                                     (select max(k.last_used_at) from identity.api_keys k where k.user_id = u.id))
                                as last_used
                        from identity.users u where u.id = :id
                        """)
                .param("last", Timestamp.from(lastSignInAt))
                .param("authTime", Timestamp.from(claims.authTime() == null ? lastSignInAt : claims.authTime()))
                .param("id", userId)
                .query((rs, n) -> Map.entry(
                        rs.getBoolean("has_email"), rs.getTimestamp("last_used").toInstant()))
                .single();
        var now = Instant.now(clock);
        return needed(claims.provider(), row.getValue(), now, properties.phone().recheckUnusedFor(), row.getKey())
                .map(check -> {
                    int started = jdbc.sql("""
                                    update identity.users set number_check = :check, number_check_since = :now,
                                        updated_at = :now, version = version + 1
                                    where id = :id and number_check is null
                                    """)
                            .param("check", check)
                            .param("now", Timestamp.from(now))
                            .param("id", userId)
                            .update();
                    if (started == 1) {
                        security.record(SecurityLog.Kind.NUMBER_CHECK_STARTED, userId, check);
                    }
                    return started == 1 && check.equals(EMAIL);
                })
                .orElse(false);
    }

    /**
     * Whether this request waits for the email check, with the address to sign in with, masked. A sign-in by a link to the
     * account's own verified email, after the check began, clears it.
     */
    Optional<String> standing(UUID userId, SignInClaims claims) {
        var check = jdbc.sql("""
                        select number_check, number_check_since, email from identity.users
                        where id = :id and number_check = 'email'
                        """)
                .param("id", userId)
                .query((rs, n) -> new Open(rs.getTimestamp("number_check_since").toInstant(), rs.getString("email")))
                .optional();
        if (check.isEmpty()) {
            return Optional.empty();
        }
        var authTime = claims.authTime();
        var stored = check.get().email();
        if (WaysIn.EMAIL_LINK.equals(claims.provider())
                && claims.emailVerified()
                && stored != null
                && stored.equalsIgnoreCase(claims.email())
                && authTime != null
                && authTime.isAfter(check.get().since())) {
            transactions.executeWithoutResult(status -> {
                int cleared = jdbc.sql("""
                                update identity.users set number_check = null, number_check_since = null,
                                    updated_at = :now, version = version + 1
                                where id = :id and number_check = 'email'
                                """)
                        .param("now", Timestamp.from(Instant.now(clock)))
                        .param("id", userId)
                        .update();
                if (cleared == 1) {
                    security.record(SecurityLog.Kind.NUMBER_CHECK_CLEARED, userId, EMAIL);
                    signOuts.elsewhere(userId, authTime, "number_check");
                }
            });
            return Optional.empty();
        }
        var email = check.get().email();
        return Optional.of(email == null ? "" : PersonalDataMask.email(email));
    }

    private record Open(Instant since, @Nullable String email) {}

    /** Whether money and the ways in are held for support (ADR 0068). */
    boolean heldForSupport(UUID userId) {
        return jdbc.sql("select exists (select 1 from identity.users where id = :id and number_check = 'support')")
                .param("id", userId)
                .query(Boolean.class)
                .single();
    }

    /**
     * Support clears the hold, or a refusal, with why, audited: the number is the account's after all. False when there was
     * neither.
     */
    boolean clear(UUID userId, String reason, AuditTrail.Actor admin) {
        return decide(userId, null, reason, admin);
    }

    /**
     * Support refuses the number: it isn't the account's. Every sign-in ends, the API keys made since the check began are
     * revoked, and a phone sign-in is refused until support clears it (ADR 0068). False when the account had no hold to
     * refuse.
     */
    boolean refuse(UUID userId, String reason, AuditTrail.Actor admin) {
        return decide(userId, REFUSED, reason, admin);
    }

    private boolean decide(UUID userId, @Nullable String to, String reason, AuditTrail.Actor admin) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var now = Instant.now(clock);
            var open = jdbc.sql("""
                            select number_check, number_check_since from identity.users
                            where id = :id and number_check in ('support', 'refused') for update
                            """)
                    .param("id", userId)
                    .query((rs, n) -> new Held(
                            rs.getString("number_check"),
                            rs.getTimestamp("number_check_since").toInstant()))
                    .optional();
            if (open.isEmpty() || (to != null && !open.get().check().equals(SUPPORT))) {
                return false;
            }
            var from = open.get().check();
            jdbc.sql("""
                            update identity.users set number_check = :to, number_check_since = :since,
                                updated_at = :now, version = version + 1
                            where id = :id
                            """)
                    .param("to", to)
                    .param("since", to == null ? null : Timestamp.from(now))
                    .param("now", Timestamp.from(now))
                    .param("id", userId)
                    .update();
            if (to == null) {
                security.record(SecurityLog.Kind.NUMBER_CHECK_CLEARED, userId, SUPPORT);
            } else {
                signOuts.endAllNow(userId);
                apiKeys.revokeMadeSince(userId, open.get().since());
                security.record(SecurityLog.Kind.NUMBER_CHECK_REFUSED, userId, SUPPORT);
            }
            audit.record(new AuditTrail.Entry(
                    admin,
                    to == null ? "user.number_check_cleared" : "user.number_check_refused",
                    "user",
                    userId.toString(),
                    reason.strip(),
                    Map.of("numberCheck", from),
                    to == null ? Map.of() : Map.of("numberCheck", to)));
            return true;
        }));
    }

    private record Held(String check, Instant since) {}
}
