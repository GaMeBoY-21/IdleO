package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Markets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Where a host's payouts go outside India (ADR 0066): their own connected account at Stripe, kept as a {@link PayoutMethods}
 * row with the account in place of a UPI ID. It's {@code checking} until Stripe says it can be paid, then {@code active}, and
 * {@code suspect}, unpaid, whenever Stripe says it can't. Only Stripe's API says so: coming back from its pages, or a
 * webhook, only has us ask.
 */
@Component
class ConnectedAccounts {

    private static final Logger log = LoggerFactory.getLogger(ConnectedAccounts.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final StripeConnect stripe;
    private final Pans payees;
    private final AccountProfiles profiles;
    private final Markets markets;
    private final IdGenerator ids;
    private final Clock clock;
    private final String hostSite;

    ConnectedAccounts(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            StripeConnect stripe,
            Pans payees,
            AccountProfiles profiles,
            Markets markets,
            IdGenerator ids,
            Clock clock,
            @Value("${payouts.host-site-url}") String hostSite) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.stripe = stripe;
        this.payees = payees;
        this.profiles = profiles;
        this.markets = markets;
        this.ids = ids;
        this.clock = clock;
        this.hostSite = hostSite.replaceAll("/+$", "");
    }

    /** Payouts through Stripe aren't for this person's country, or aren't set up here. */
    static final class Unavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /**
     * Records who the person is and opens their account the first time; returns Stripe's page for them, to finish or carry on.
     *
     * @throws Pans.Malformed when the name or the tax number isn't the right shape
     * @throws Unavailable when their country's hosts aren't paid through Stripe
     */
    String onboard(UUID userId, String name, @Nullable String taxType, @Nullable String taxNumber) {
        var country = profiles.of(userId).country();
        if (markets.of(country).payoutProvider() != Markets.PayoutBy.STRIPE_CONNECT || !stripe.enabled()) {
            throw new Unavailable();
        }
        payees.name(userId, country, name, taxType, taxNumber);
        var row = Optional.ofNullable(transactions.execute(status -> {
                    lock(userId);
                    return of(userId).orElseGet(() -> {
                        var id = ids.newId();
                        jdbc.sql("""
                                        insert into payouts.methods (id, user_id, provider, state, account_status, checked_at)
                                        values (:id, :userId, 'stripe-connect', 'checking', 'started', :now)
                                        """)
                                .param("id", id)
                                .param("userId", userId)
                                .param("now", Timestamp.from(now()))
                                .update();
                        return of(userId).orElseThrow();
                    });
                }))
                .orElseThrow();
        var account = row.fundAccountId();
        if (account == null) {
            // Named by the row, so one whose answer was lost is the same account, not a second.
            account = stripe.open(userId, country, row.id().toString()).id();
            jdbc.sql("update payouts.methods set fund_account_id = :account where id = :id and fund_account_id is null")
                    .param("account", account)
                    .param("id", row.id())
                    .update();
        }
        return stripe.onboarding(account, hostSite + "/payout-details/");
    }

    /** The person's connected account, if they have one. */
    Optional<PayoutMethods.Method> of(UUID userId) {
        return jdbc.sql("select * from payouts.methods where user_id = :userId and provider = 'stripe-connect'")
                .param("userId", userId)
                .query(PayoutMethods::method)
                .optional();
    }

    /** Asks Stripe how the person's account stands; out of reach, it stays as it was. */
    void check(UUID userId) {
        of(userId).map(PayoutMethods.Method::fundAccountId).ifPresent(account -> {
            try {
                apply(stripe.account(account));
            } catch (PayoutProvider.Refused | PayoutProvider.Unreachable e) {
                log.warn("Stripe couldn't say how an account stands: {}", e.getMessage());
            }
        });
    }

    /** A webhook about an account: asked for again, so an old event never says more than Stripe does now. */
    void changed(String accountId) {
        boolean ours =
                jdbc.sql("""
                        select exists (select 1 from payouts.methods
                                       where provider = 'stripe-connect' and fund_account_id = :account)
                        """).param("account", accountId).query(Boolean.class).single();
        if (ours) {
            apply(stripe.account(accountId));
        } else {
            log.warn("Stripe told us of an account that isn't one of our hosts'");
        }
    }

    private void apply(StripeConnect.Account account) {
        var status = account.payable()
                ? "ready"
                : account.needsMore() ? (account.submitted() ? "needs_more" : "started") : "in_review";
        int changed = jdbc.sql("""
                        update payouts.methods
                        set state = case when :payable then 'active'
                                         when state in ('active', 'suspect') then 'suspect'
                                         else 'checking' end,
                            confirmed_at = case when :payable then coalesce(confirmed_at, :now) else confirmed_at end,
                            account_status = :status, checked_at = :now
                        where provider = 'stripe-connect' and fund_account_id = :account
                          and account_status is distinct from :status
                        """)
                .param("payable", account.payable())
                .param("status", status)
                .param("now", Timestamp.from(now()))
                .param("account", account.id())
                .update();
        if (changed > 0) {
            log.info("A host's Stripe account is {}", status);
        }
    }

    private void lock(UUID userId) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "payout-method:" + userId)
                .query((rs, n) -> null)
                .list();
    }

    private Instant now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
