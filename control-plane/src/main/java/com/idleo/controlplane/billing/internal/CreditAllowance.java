package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MoneyText;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.InviteCredits;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The free credit an admin gives without another's approval (ADR 0083): a small grant, and the credit an invite brings. At
 * most {@code at-once-paise} each and {@code at-once-day-paise} in any 24 hours, in rupees whatever the account's currency.
 *
 * <p>What's counted is {@code billing.credit_allowance_uses}, read and added to under the admin's own lock, held until the
 * transaction ends, so two at once can't both fit in the room that's left for one. The money itself moves only through
 * {@link CreditGrants}.
 */
@Component
class CreditAllowance implements InviteCredits {

    static final Duration DAY = Duration.ofHours(24);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final CreditGrants grants;
    private final CreditProperties limits;
    private final ExchangeRates rates;
    private final AccountProfiles profiles;
    private final IdGenerator ids;
    private final Clock clock;

    CreditAllowance(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            CreditGrants grants,
            CreditProperties limits,
            ExchangeRates rates,
            AccountProfiles profiles,
            IdGenerator ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.grants = grants;
        this.limits = limits;
        this.rates = rates;
        this.profiles = profiles;
        this.ids = ids;
        this.clock = clock;
    }

    /** The most one grant may give at once. */
    Money most() {
        return Paise.of(limits.atOncePaise());
    }

    /** The most one admin may give at once in 24 hours. */
    Money mostInADay() {
        return Paise.of(limits.atOnceDayPaise());
    }

    /** What the admin may still give at once. */
    Money left(UUID adminId) {
        var used = jdbc.sql("""
                        select coalesce(sum(amount_paise), 0) from billing.credit_allowance_uses
                        where admin_id = :admin and released_at is null
                          and (given_at > :dayAgo or (given_at is null and expires_at > :now))
                        """)
                .param("admin", adminId)
                .param("dayAgo", Timestamp.from(now().minus(DAY)))
                .param("now", Timestamp.from(now()))
                .query(Long.class)
                .single();
        return Paise.of(Math.max(0, limits.atOnceDayPaise() - used));
    }

    /**
     * Gives the credit now when it's within both limits; empty when it isn't, and nothing has changed: it needs another
     * admin. The same key again answers with what it gave the first time, even once there's no room left.
     */
    Optional<CreditGrants.GrantOutcome> grantAtOnce(
            UUID adminId, UUID userId, long minorUnits, String reason, String key, AuditTrail.Actor actor) {
        return Optional.ofNullable(transactions.execute(status -> {
            lock(adminId);
            if (!grants.made(key)) {
                var amount = inRupees(profiles.of(userId).money(minorUnits));
                if (amount.isEmpty()
                        || amount.get().isGreaterThan(most())
                        || amount.get().isGreaterThan(left(adminId))) {
                    return null;
                }
                var now = Timestamp.from(now());
                jdbc.sql("""
                                insert into billing.credit_allowance_uses
                                    (id, admin_id, kind, amount_paise, currency, created_at, given_at)
                                values (:id, :admin, 'grant', :amount, :currency, :now, :now)
                                """)
                        .param("id", ids.newId())
                        .param("admin", adminId)
                        .param("amount", amount.get().minorUnits())
                        .param("currency", amount.get().currencyCode())
                        .param("now", now)
                        .update();
            }
            return grants.grant(userId, minorUnits, reason, key, actor);
        }));
    }

    @Override
    public void keepRoom(UUID inviteId, UUID adminId, Money credit, Instant until) {
        transactions.executeWithoutResult(status -> {
            lock(adminId);
            if (credit.isGreaterThan(most())) {
                throw new Refused("An invite can bring at most " + MoneyText.format(most()) + " of free credit.");
            }
            checkRoom(adminId, credit);
            jdbc.sql("""
                            insert into billing.credit_allowance_uses
                                (id, admin_id, kind, amount_paise, currency, created_at, expires_at)
                            values (:id, :admin, 'invite', :amount, :currency, :now, :until)
                            """)
                    .param("id", inviteId)
                    .param("admin", adminId)
                    .param("amount", credit.minorUnits())
                    .param("currency", credit.currencyCode())
                    .param("now", Timestamp.from(now()))
                    .param("until", Timestamp.from(until))
                    .update();
        });
    }

    @Override
    public void giveBackRoom(UUID inviteId) {
        jdbc.sql("""
                        update billing.credit_allowance_uses set released_at = :now
                        where id = :id and kind = 'invite' and given_at is null and released_at is null
                        """).param("now", Timestamp.from(now())).param("id", inviteId).update();
    }

    private record Kept(UUID adminId, Money credit) {}

    @Override
    public void give(UUID inviteId, UUID userId, String reason, AuditTrail.Actor actor) {
        transactions.executeWithoutResult(status -> {
            var kept = jdbc.sql("""
                            select admin_id, amount_paise, currency from billing.credit_allowance_uses
                            where id = :id and kind = 'invite' and released_at is null
                            """)
                    .param("id", inviteId)
                    .query((rs, n) -> new Kept(
                            rs.getObject("admin_id", UUID.class),
                            Money.of(rs.getLong("amount_paise"), rs.getString("currency"))))
                    .optional()
                    .orElseThrow(() -> new Refused("This invite brings no free credit."));
            lock(kept.adminId());
            var now = now();
            // Its room lapses with the invite, so credit still owed after that needs room of its own again.
            int stillKept = jdbc.sql("""
                            update billing.credit_allowance_uses set given_at = :now
                            where id = :id and given_at is null and expires_at > :now
                            """)
                    .param("now", Timestamp.from(now))
                    .param("id", inviteId)
                    .update();
            if (stillKept == 0 && !grants.made(key(inviteId))) {
                checkRoom(kept.adminId(), kept.credit());
                jdbc.sql("update billing.credit_allowance_uses set given_at = :now where id = :id")
                        .param("now", Timestamp.from(now))
                        .param("id", inviteId)
                        .update();
            }
            try {
                var amount = rates.equivalent(kept.credit(), profiles.of(userId).currency());
                grants.grant(userId, amount, reason, key(inviteId), actor);
            } catch (CreditGrants.Refused e) {
                throw new Refused(e.getMessage());
            }
        });
    }

    /** The grant's idempotency key: the invite's id, so an invite gives its credit once whatever asks. */
    private static String key(UUID inviteId) {
        return "invite:" + inviteId;
    }

    private void checkRoom(UUID adminId, Money credit) {
        var left = left(adminId);
        if (credit.isGreaterThan(left)) {
            throw new Refused("An admin can give " + MoneyText.format(mostInADay())
                    + " of free credit in 24 hours without another's approval, invites not used yet included, and "
                    + MoneyText.format(left) + " of it is left.");
        }
    }

    /** One at a time for an admin, until this transaction ends. */
    private void lock(UUID adminId) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "credit-allowance:" + adminId)
                .query((rs, n) -> true)
                .single();
    }

    /** {@code amount} in the limits' currency, rounded up; empty with no rate, so it's never waved through. */
    private Optional<Money> inRupees(Money amount) {
        var quote = rates.current(amount.currency());
        return quote.covers(Paise.INR)
                ? Optional.of(quote.convert(amount, Paise.INR, RoundingMode.CEILING))
                : Optional.empty();
    }

    private Instant now() {
        return Instant.now(clock);
    }
}
