package com.idleo.controlplane.privacy.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.PersonalData;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.AccountReadiness;
import com.idleo.controlplane.identity.SecurityLog;
import com.idleo.controlplane.identity.SignInProofs;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moving an email or a number off an account the person no longer wants (ADR 0068). Linking it to the account they're in
 * failed because another IdleO account has it; they proved that one too by signing in to it just now. Never a merge:
 *
 * <ul>
 *   <li>when the other account is empty (nothing stops its deletion, and no module keeps a history of it: no bought credit,
 *       sessions past free credit, laptops, payout details or payouts), it's closed now, by the deletion's own erasure
 *       without the waiting period, since there's nothing to keep, and its provider account goes with it, so the email or
 *       number is free to link here;
 *   <li>when it has a history, nothing happens: 409 {@code account-has-history}, and support decides. Money ledgers are
 *       never merged by code.
 * </ul>
 */
@Service
class AccountMoves {

    enum Verdict {
        MOVE,
        NOT_PROVEN,
        HAS_HISTORY
    }

    private final SignInProofs proofs;
    private final Deletions deletions;
    private final Erasure erasure;
    private final List<PersonalData> modules;
    private final AccountReadiness readiness;
    private final SecurityLog security;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;

    AccountMoves(
            SignInProofs proofs,
            Deletions deletions,
            Erasure erasure,
            List<PersonalData> modules,
            AccountReadiness readiness,
            SecurityLog security,
            JdbcClient jdbc,
            TransactionTemplate transactions,
            IdGenerator ids,
            Clock clock) {
        this.proofs = proofs;
        this.deletions = deletions;
        this.erasure = erasure;
        this.modules = List.copyOf(modules);
        this.readiness = readiness;
        this.security = security;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
    }

    /** What may happen: the other account proven and not this one, then empty. */
    static Verdict judge(UUID keep, @org.jspecify.annotations.Nullable UUID other, boolean blocked, boolean history) {
        if (other == null || other.equals(keep)) {
            return Verdict.NOT_PROVEN;
        }
        return blocked || history ? Verdict.HAS_HISTORY : Verdict.MOVE;
    }

    /** Closes the account {@code otherSignIn} proves, for {@code keep}'s person; throws when it may not. */
    void move(UUID keep, String otherSignIn) {
        readiness.requireForWaysIn(keep);
        var other = proofs.accountOf(otherSignIn, Deletions.FRESH).orElse(null);
        var verdict = judge(
                keep,
                other,
                other != null && !deletions.blockers(other).isEmpty(),
                other != null && modules.stream().anyMatch(module -> module.hasHistory(other)));
        switch (verdict) {
            case NOT_PROVEN ->
                throw ApiProblem.of(
                        Problem.SIGN_IN_PROOF_INVALID, "Sign in to the other account again, then try this at once.");
            case HAS_HISTORY ->
                throw ApiProblem.of(
                        Problem.ACCOUNT_HAS_HISTORY,
                        "The other account has been used, so we can't close it here. Write to us from Help.");
            case MOVE -> {}
        }
        var request = transactions.execute(status -> {
            var now = Timestamp.from(Instant.now(clock));
            var open = deletions.latest(other).filter(Deletions::open);
            if (open.isPresent()) {
                // Already on its way out: it goes now instead.
                jdbc.sql("""
                                update privacy.deletion_requests
                                set state = 'scheduled', confirmed_at = coalesce(confirmed_at, :now), delete_after = :now,
                                    confirm_token_hash = null
                                where id = :id and state in ('awaiting_confirmation', 'scheduled')
                                """).param("now", now).param("id", open.get().id()).update();
                security.record(SecurityLog.Kind.ACCOUNT_MOVED, other, "closed");
                security.record(SecurityLog.Kind.ACCOUNT_MOVED, keep, "kept");
                return open.get().id();
            }
            var id = ids.newId();
            jdbc.sql("""
                            insert into privacy.deletion_requests
                                (id, user_id, state, requested_at, confirm_expires_at, confirmed_at, delete_after)
                            values (:id, :user, 'scheduled', :now, :now, :now, :now)
                            """).param("id", id).param("user", other).param("now", now).update();
            security.record(SecurityLog.Kind.ACCOUNT_MOVED, other, "closed");
            security.record(SecurityLog.Kind.ACCOUNT_MOVED, keep, "kept");
            return id;
        });
        // Now, not at the next sweep: the person links the email or number as soon as this answers. Should another
        // instance hold the erasure's lock, the sweep finishes it shortly.
        erasure.erase(request, Erasure.STEPS);
    }
}
