package com.idleo.controlplane.billing.internal;

import static com.idleo.controlplane.billing.internal.LedgerEntry.credit;
import static com.idleo.controlplane.billing.internal.LedgerEntry.debit;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MoneyText;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.billing.FreeCreditAdded;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.UserDirectory;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Free credit (ADR 0014): a grant debits {@code promotions} and credits the renter's wallet, into a free lot of its
 * own that expires {@code legal.credit.free-expires-after} later (ADR 0039); a reversal posts the opposite, from
 * that lot. Each writes an append-only record and a row in the audit log (ADR 0027) in
 * the same database transaction as its ledger posting, and each is safe to re-run: a grant by its
 * idempotency key, a reversal by the grant it reverses. The operator commands, the admin console and an invite's credit
 * ({@link CreditAllowance}) all call these methods. Whoever an admin or an invite gives credit to is told once ({@link
 * FreeCreditAdded}).
 */
@Service
@EnableConfigurationProperties(CreditProperties.class)
class CreditGrants {

    static final String GRANT_REF = "credit_grant";
    static final String REVERSAL_REF = "credit_grant_reversal";

    private final Ledger ledger;
    private final UserDirectory users;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final CreditProperties limits;
    private final AuditTrail audit;
    private final LegalSettings legal;
    private final ExchangeRates rates;
    private final AccountProfiles profiles;
    private final ApplicationEventPublisher events;

    CreditGrants(
            Ledger ledger,
            UserDirectory users,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            IdGenerator ids,
            Clock clock,
            CreditProperties limits,
            AuditTrail audit,
            LegalSettings legal,
            ExchangeRates rates,
            AccountProfiles profiles,
            ApplicationEventPublisher events) {
        this.events = events;
        this.rates = rates;
        this.profiles = profiles;
        this.legal = legal;
        this.ledger = ledger;
        this.users = users;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.ids = ids;
        this.clock = clock;
        this.limits = limits;
        this.audit = audit;
    }

    record Grant(
            UUID id,
            UUID userId,
            Money amount,
            String reason,
            String grantedBy,
            String idempotencyKey,
            UUID txnId,
            Instant createdAt) {}

    record Reversal(UUID id, UUID grantId, String reason, String reversedBy, UUID txnId, Instant createdAt) {}

    /** A grant, and whether this call made it ({@code false}: the key had already been granted). */
    record GrantOutcome(Grant grant, boolean created, Money walletBalance) {}

    /** A reversal, and whether this call made it ({@code false}: the grant was already reversed). */
    record ReversalOutcome(Reversal reversal, Grant grant, boolean created, Money walletBalance) {}

    /** The request was refused; nothing changed. */
    static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    /** The same, of {@code minorUnits} of the user's own currency (ADR 0066). */
    GrantOutcome grant(UUID userId, long minorUnits, String reason, String idempotencyKey, AuditTrail.Actor actor) {
        return grant(userId, profiles.of(userId).money(minorUnits), reason, idempotencyKey, actor);
    }

    /**
     * Grants free credit. The same key again, for the same user and amount, changes nothing and returns
     * the original grant; for anything else it's refused.
     */
    GrantOutcome grant(UUID userId, Money amount, String reason, String idempotencyKey, AuditTrail.Actor actor) {
        requireText(reason, "a reason");
        requireText(idempotencyKey, "an idempotency key");
        if (!amount.isPositive()) {
            throw new Refused("the amount must be above zero");
        }
        var most = rates.equivalent(Paise.of(limits.maxGrantPaise()), amount.currency());
        if (amount.isGreaterThan(most)) {
            throw new Refused("one grant may give at most " + MoneyText.format(most) + "; this asks for "
                    + MoneyText.format(amount));
        }
        if (!users.exists(userId)) {
            throw new Refused("there is no user " + userId);
        }
        return Objects.requireNonNull(transactions.execute(status -> {
            var txnId = derivedId(GRANT_REF, idempotencyKey);
            var grant =
                    new Grant(ids.newId(), userId, amount, reason.strip(), actor.label(), idempotencyKey, txnId, now());
            // Any conflict: the transaction's id comes from the key too, and two at once can meet on either first.
            int inserted = jdbc.sql("""
                            insert into billing.credit_grants
                                (id, user_id, amount_paise, currency, reason, granted_by, idempotency_key, txn_id,
                                 created_at)
                            values (:id, :userId, :amount, :currency, :reason, :grantedBy, :key, :txnId, :createdAt)
                            on conflict do nothing
                            """)
                    .param("id", grant.id())
                    .param("userId", userId)
                    .param("amount", amount.minorUnits())
                    .param("currency", amount.currencyCode())
                    .param("reason", grant.reason())
                    .param("grantedBy", grant.grantedBy())
                    .param("key", idempotencyKey)
                    .param("txnId", txnId)
                    .param("createdAt", Timestamp.from(grant.createdAt()))
                    .update();
            if (inserted == 0) {
                var existing = findGrantByKey(idempotencyKey).orElseThrow();
                if (!existing.userId().equals(userId) || !existing.amount().equals(amount)) {
                    throw new Refused("the key " + idempotencyKey + " was already used for grant " + existing.id()
                            + " of " + existing.amount().minorUnits() + " paise to user " + existing.userId());
                }
                return new GrantOutcome(
                        existing, false, ledger.lockWallet(userId).balance());
            }
            var wallet = ledger.lockWallet(userId);
            var after = wallet.balance().plus(amount);
            var cap = rates.equivalent(Paise.of(limits.maxWalletPaise()), after.currency());
            if (after.isGreaterThan(cap)) {
                throw new Refused("the grant would take the wallet to " + MoneyText.format(after)
                        + ", above the cap of " + MoneyText.format(cap));
            }
            var lot = ledger.openLot(
                    userId,
                    CreditLot.Kind.FREE,
                    GRANT_REF,
                    grant.id(),
                    amount,
                    grant.createdAt().plus(legal.credit().freeExpiresAfter()));
            ledger.post(new LedgerTransaction(
                    txnId,
                    GRANT_REF,
                    grant.id(),
                    List.of(
                            debit(Account.PROMOTIONS, null, amount),
                            LedgerEntry.creditLot(Account.RENTER_WALLET, userId, amount, lot.id()))));
            audit.record(new AuditTrail.Entry(
                    actor,
                    "credit.grant",
                    "user",
                    userId.toString(),
                    grant.reason(),
                    Map.of("balancePaise", wallet.balance().minorUnits()),
                    moneyChange(grant.id(), txnId, amount, after)));
            // Last, so nothing can refuse the grant once it's announced.
            if (actor.kind() != AuditTrail.Actor.Kind.OPERATOR) {
                events.publishEvent(new FreeCreditAdded(grant.id(), userId, amount.minorUnits()));
            }
            return new GrantOutcome(grant, true, after);
        }));
    }

    /**
     * Reverses a grant with a new, opposite transaction; the grant itself never changes. Reversing it
     * again changes nothing. Refused if the wallet's available balance can't cover it: credit already
     * spent or reserved can't be taken back.
     */
    ReversalOutcome reverse(UUID grantId, String reason, AuditTrail.Actor actor) {
        requireText(reason, "a reason");
        return Objects.requireNonNull(transactions.execute(status -> {
            var grant = findGrant(grantId).orElseThrow(() -> new Refused("there is no grant " + grantId));
            var reversal = new Reversal(
                    ids.newId(),
                    grantId,
                    reason.strip(),
                    actor.label(),
                    derivedId(REVERSAL_REF, grantId.toString()),
                    now());
            // Any conflict: the transaction's id comes from the grant too, and two at once can meet on either first.
            int inserted = jdbc.sql("""
                            insert into billing.credit_grant_reversals
                                (id, grant_id, reason, reversed_by, txn_id, created_at)
                            values (:id, :grantId, :reason, :reversedBy, :txnId, :createdAt)
                            on conflict do nothing
                            """)
                    .param("id", reversal.id())
                    .param("grantId", grantId)
                    .param("reason", reversal.reason())
                    .param("reversedBy", reversal.reversedBy())
                    .param("txnId", reversal.txnId())
                    .param("createdAt", Timestamp.from(reversal.createdAt()))
                    .update();
            if (inserted == 0) {
                var existing = findReversal(grantId).orElseThrow();
                return new ReversalOutcome(
                        existing,
                        grant,
                        false,
                        ledger.lockWallet(grant.userId()).balance());
            }
            var wallet = ledger.lockWallet(grant.userId());
            if (grant.amount().isGreaterThan(wallet.available())) {
                throw new Refused("the wallet has " + wallet.available().minorUnits()
                        + " paise available, less than the " + grant.amount().minorUnits()
                        + " paise grant: credit already spent or reserved can't be reversed");
            }
            // Grants made before lots were moved into one lot a renter (V49), so theirs comes from that lot.
            var lot = ledger.lotOf(GRANT_REF, grant.id())
                    .or(() -> ledger.lotOf("free_lot_migration", grant.userId()))
                    .orElseThrow(() -> new Refused("grant " + grantId + " has no credit lot to take it back from"));
            if (grant.amount().isGreaterThan(lot.remaining())) {
                throw new Refused("the grant's credit has " + lot.remaining().minorUnits() + " paise left of "
                        + grant.amount().minorUnits() + ": credit already spent can't be reversed");
            }
            ledger.post(new LedgerTransaction(
                    reversal.txnId(),
                    REVERSAL_REF,
                    reversal.id(),
                    List.of(
                            LedgerEntry.debitLot(Account.RENTER_WALLET, grant.userId(), grant.amount(), lot.id()),
                            credit(Account.PROMOTIONS, null, grant.amount()))));
            var after = wallet.balance().minus(grant.amount());
            audit.record(new AuditTrail.Entry(
                    actor,
                    "credit.reverse",
                    "credit_grant",
                    grantId.toString(),
                    reversal.reason(),
                    Map.of(
                            "balancePaise",
                            wallet.balance().minorUnits(),
                            "userId",
                            grant.userId().toString()),
                    moneyChange(reversal.id(), reversal.txnId(), grant.amount().negate(), after)));
            return new ReversalOutcome(reversal, grant, true, after);
        }));
    }

    /** What a grant or reversal did, for the audit log: its record, ledger transaction, amount and the new balance. */
    private static Map<String, Object> moneyChange(UUID recordId, UUID txnId, Money amount, Money balance) {
        var change = new LinkedHashMap<String, Object>();
        change.put("id", recordId.toString());
        change.put("txnId", txnId.toString());
        change.put("amountPaise", amount.minorUnits());
        change.put("balancePaise", balance.minorUnits());
        return change;
    }

    /** A transaction id derived from what caused it, so the same cause always posts the same txn_id. */
    private static UUID derivedId(String kind, String cause) {
        return UUID.nameUUIDFromBytes((kind + ":" + cause).getBytes(StandardCharsets.UTF_8));
    }

    private static void requireText(String value, String what) {
        if (value == null || value.isBlank()) {
            throw new Refused(what + " is required");
        }
    }

    /** Whether {@code idempotencyKey} has made its grant. */
    boolean made(String idempotencyKey) {
        return findGrantByKey(idempotencyKey).isPresent();
    }

    private Optional<Grant> findGrantByKey(String idempotencyKey) {
        return jdbc.sql("select * from billing.credit_grants where idempotency_key = :key")
                .param("key", idempotencyKey)
                .query(CreditGrants::grant)
                .optional();
    }

    private Optional<Grant> findGrant(UUID grantId) {
        return jdbc.sql("select * from billing.credit_grants where id = :id")
                .param("id", grantId)
                .query(CreditGrants::grant)
                .optional();
    }

    private Optional<Reversal> findReversal(UUID grantId) {
        return jdbc.sql("select * from billing.credit_grant_reversals where grant_id = :grantId")
                .param("grantId", grantId)
                .query((rs, n) -> new Reversal(
                        rs.getObject("id", UUID.class),
                        rs.getObject("grant_id", UUID.class),
                        rs.getString("reason"),
                        rs.getString("reversed_by"),
                        rs.getObject("txn_id", UUID.class),
                        rs.getTimestamp("created_at").toInstant()))
                .optional();
    }

    private static Grant grant(ResultSet rs, int row) throws SQLException {
        return new Grant(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                Money.of(rs.getLong("amount_paise"), rs.getString("currency")),
                rs.getString("reason"),
                rs.getString("granted_by"),
                rs.getString("idempotency_key"),
                rs.getObject("txn_id", UUID.class),
                rs.getTimestamp("created_at").toInstant());
    }

    /** Now, to the microsecond PostgreSQL stores, so a returned time equals the stored one on every OS. */
    private Instant now() {
        return Instant.now(clock);
    }
}
