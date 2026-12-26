package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.PersonalDataMask;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.SecurityLog;
import com.idleo.controlplane.identity.WayInChanged;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Recycled numbers (ADR 0068). Carriers give a number nobody uses to someone new, who could then sign in by SMS to the
 * account it belonged to. So a phone sign-in to an account unused for {@code identity.phone.recheck-unused-for} (90 days)
 * is checked once:
 *
 * <ul>
 *   <li>with a verified email ({@code email}): the number comes off the account, here and at the provider, and nothing
 *       signs in until the person signs in once by a code sent to that email. That sign-in clears it and ends every
 *       sign-in before it. Nothing else does: whoever holds the number held the provider's account too, so could have linked
 *       their own Google account to it, changed its email or set a password there, and the provider has one name for a
 *       password and an opened email. So the proof is our own record that the code was confirmed ({@link
 *       EmailCodes#proved}, ADR 0084), never the token's word;
 *   <li>without one ({@code support}): the phone sign-in carries on, but top-ups, payouts and changes to the ways in are
 *       held until support clears it, audited.
 * </ul>
 *
 * <p>Either way the account is locked down at the provider as the check starts ({@link ProviderLockdown}): every way in
 * linked there since the account was last used comes off, any password goes, and every session it has there ends, so nobody
 * holding the number can link anything more or come back by a password they set. While a check stands the account doesn't follow the provider's ways in, email or number
 * ({@link WayInFollower}), and only the ways it had before signs in ({@code SignInService}).
 *
 * <p>Support decides a held account from the console's queue: cleared, the number is the account's and everything carries
 * on; refused ({@code refused}), it isn't, so the number comes off the account here and at the provider, every session
 * ends, and no phone sign-in reaches the account until support clears it, while its other ways in still sign in. Each is
 * audited and in the security log.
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
    private final EmailCodes codes;
    private final AuditTrail audit;
    private final IdentityProperties properties;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;

    NumberChecks(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            SecurityLog security,
            SignOuts signOuts,
            ApiKeyStore apiKeys,
            EmailCodes codes,
            AuditTrail audit,
            IdentityProperties properties,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.security = security;
        this.signOuts = signOuts;
        this.apiKeys = apiKeys;
        this.codes = codes;
        this.audit = audit;
        this.properties = properties;
        this.events = events;
        this.ids = ids;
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

    /**
     * A new sign-in, in the caller's transaction: starts the check when it's needed and none is open, and locks the account
     * down at the provider; the check it started, if it did.
     */
    @Nullable
    String afterSignIn(UUID userId, Instant lastSignInAt, SignInClaims claims) {
        if (!WaysIn.PHONE.equals(claims.provider())) {
            return null;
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
                    if (started != 1) {
                        return null;
                    }
                    security.record(SecurityLog.Kind.NUMBER_CHECK_STARTED, userId, check);
                    // With an email to come back by, the number goes; without one it's the only way in, kept for
                    // support.
                    lockDown(userId, check.equals(EMAIL), true);
                    return check;
                })
                .orElse(null);
    }

    /** Every provider id a way in can have there: what's kept when the account never had its ways in read. */
    static final Set<String> EVERY_WAY = Set.of(WaysIn.GOOGLE, WaysIn.EMAIL, WaysIn.PHONE);

    /**
     * Asks the provider, after this transaction, to take off every way in the account didn't have when it was last used, and
     * any password, which whoever held the number could have set; and the number too with {@code takeNumber}, which also goes from the account here at once.
     */
    private void lockDown(UUID userId, boolean takeNumber, boolean endSessions) {
        var keep = new HashSet<>(jdbc.sql("select ways_in, ways_in_seen_at from identity.users where id = :id")
                .param("id", userId)
                .query((rs, n) -> {
                    if (rs.getTimestamp("ways_in_seen_at") == null) {
                        return EVERY_WAY;
                    }
                    var codes = rs.getArray("ways_in");
                    return providerIds(WaysIn.fromCodes(codes == null ? null : (String[]) codes.getArray()));
                })
                .single());
        if (takeNumber) {
            keep.remove(WaysIn.PHONE);
            takeNumber(userId);
        }
        jdbc.sql("update identity.users set password_set_at = null where id = :id")
                .param("id", userId)
                .update();
        events.publishEvent(new ProviderLockdown(userId, Set.copyOf(keep), endSessions));
    }

    /** The provider's own ids for these ways in. */
    static Set<String> providerIds(Set<WaysIn.Way> ways) {
        var ids = new HashSet<String>();
        for (var way : ways) {
            ids.add(
                    switch (way) {
                        case GOOGLE -> WaysIn.GOOGLE;
                        case EMAIL -> WaysIn.EMAIL;
                        case PHONE -> WaysIn.PHONE;
                    });
        }
        return Set.copyOf(ids);
    }

    /** The number comes off the account, so whoever holds it now can make an account of their own with it; the owner is told. */
    private void takeNumber(UUID userId) {
        var now = Instant.now(clock);
        int taken = jdbc.sql("""
                        update identity.users set phone_number = null, ways_in = array_remove(ways_in, 'phone'),
                            updated_at = :now, version = version + 1
                        where id = :id and phone_number is not null
                        """)
                .param("now", Timestamp.from(now))
                .param("id", userId)
                .update();
        if (taken == 1) {
            security.record(SecurityLog.Kind.WAY_IN_REMOVED, userId, "phone_number_check");
            events.publishEvent(new WayInChanged(userId, ids.newId(), WaysIn.Way.PHONE.code(), "removed", now));
        }
    }

    /**
     * Whether this request waits for the email check, with the address to sign in with, masked. A sign-in by a code we sent
     * to the account's own verified email, confirmed after the check began, clears it.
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
        if (WaysIn.EMAIL.equals(claims.provider())
                && claims.emailVerified()
                && stored != null
                && stored.equalsIgnoreCase(claims.email())
                && authTime != null
                && authTime.isAfter(check.get().since())
                && codes.proved(stored, authTime, check.get().since())) {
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
                    // Anything linked at the provider in the moment before the lockdown comes off too.
                    lockDown(userId, false, false);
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
                lockDown(userId, true, true);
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
