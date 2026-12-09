package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.SecurityLog;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Signing out everywhere (ADR 0062): every ID token from a sign-in before now is refused from the next request, on
 * every device, however recently it was refreshed, since a refreshed token keeps the {@code auth_time} of its sign-in.
 * The person does it from Account; an admin does it for an account that was taken over, with a reason, audited. API keys
 * aren't sign-ins: each is revoked on its own (API keys), or all of them by suspending the account.
 */
@Service
class SignOuts {

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final SecurityLog security;
    private final AuditTrail audit;
    private final Clock clock;

    SignOuts(JdbcClient jdbc, TransactionTemplate transactions, SecurityLog security, AuditTrail audit, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.security = security;
        this.audit = audit;
        this.clock = clock;
    }

    /** The person signs every sign-in of theirs out, this one too. */
    void everywhere(UUID userId) {
        transactions.executeWithoutResult(status -> {
            end(userId);
            security.record(SecurityLog.Kind.SIGNED_OUT_EVERYWHERE, userId, "self");
        });
    }

    /** An admin signs every sign-in of the account out, with why. */
    void everywhere(UUID userId, String reason, AuditTrail.Actor admin) {
        transactions.executeWithoutResult(status -> {
            var before = end(userId);
            security.record(SecurityLog.Kind.SIGNED_OUT_EVERYWHERE, userId, "admin");
            audit.record(new AuditTrail.Entry(
                    admin,
                    "user.sign_out_everywhere",
                    "user",
                    userId.toString(),
                    reason.strip(),
                    before == null ? Map.of() : Map.of("tokensValidAfter", before.toString()),
                    Map.of("tokensValidAfter", validAfter().toString())));
        });
    }

    /**
     * Every sign-in but the one that signed in at {@code keep} (a token's {@code auth_time}) and any later, after a way in
     * was removed or changed (ADR 0068): the person carries on, every other device signs in again. With no time to keep,
     * every sign-in ends. Never moves the line back: an earlier sign-out still stands. In the caller's transaction.
     */
    void elsewhere(UUID userId, @Nullable Instant keep, String why) {
        if (keep == null) {
            end(userId);
        } else {
            jdbc.sql("""
                            update identity.users
                            set tokens_valid_after = :keep, updated_at = :now, version = version + 1
                            where id = :id and (tokens_valid_after is null or tokens_valid_after < :keep)
                            """)
                    .param("keep", Timestamp.from(keep))
                    .param("now", Timestamp.from(clock.instant()))
                    .param("id", userId)
                    .update();
        }
        security.record(SecurityLog.Kind.SIGNED_OUT_EVERYWHERE, userId, why);
    }

    /** Ends every sign-in from now, in the caller's transaction: a suspension's (ADR 0068), so lifting it revives none. */
    void endAllNow(UUID userId) {
        end(userId);
    }

    /**
     * From the next whole second: {@code auth_time} is in whole seconds, so a sign-in in this same second is one from
     * before it. Returns the time it replaced, if any.
     */
    private @Nullable Instant end(UUID userId) {
        var before = jdbc.sql("select tokens_valid_after from identity.users where id = :id for update")
                .param("id", userId)
                .query((rs, n) -> rs.getTimestamp("tokens_valid_after"))
                .optional()
                .orElse(null);
        jdbc.sql("""
                        update identity.users set tokens_valid_after = :after, updated_at = :now, version = version + 1
                        where id = :id
                        """)
                .param("after", Timestamp.from(validAfter()))
                .param("now", Timestamp.from(clock.instant()))
                .param("id", userId)
                .update();
        return before == null ? null : before.toInstant();
    }

    private Instant validAfter() {
        return clock.instant().truncatedTo(ChronoUnit.SECONDS).plusSeconds(1);
    }
}
