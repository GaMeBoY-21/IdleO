package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AccountCurrencyUse;
import com.idleo.controlplane.hosts.HostOwners;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * An account's currency is fixed by its first money (ADR 0066): a refund, a report or a chargeback can come back to any of it
 * later, and must find a wallet and earnings in the currency it was in.
 */
@Component
class BillingCurrencyUse implements AccountCurrencyUse {

    private final JdbcClient jdbc;
    private final HostOwners owners;
    private final Ledger ledger;

    BillingCurrencyUse(JdbcClient jdbc, HostOwners owners, Ledger ledger) {
        this.jdbc = jdbc;
        this.owners = owners;
        this.ledger = ledger;
    }

    @Override
    public Optional<String> inUse(UUID userId) {
        var mine = new ArrayList<UUID>(List.of(userId));
        owners.ownedBy(userId).forEach(host -> mine.add(host.id()));
        boolean used = jdbc.sql("select exists (select 1 from billing.ledger_entries where owner_id in (:mine))")
                        .param("mine", mine)
                        .query(Boolean.class)
                        .single()
                || jdbc.sql("select exists (select 1 from billing.topups where user_id = :user and status = 'pending')")
                        .param("user", userId)
                        .query(Boolean.class)
                        .single();
        return used
                ? Optional.of("This account has had credit or earnings in its country's currency, so it stays there. If"
                        + " you've moved, write to us.")
                : Optional.empty();
    }

    @Override
    public void changed(UUID userId, Currency currency) {
        ledger.changeCurrency(userId, currency);
    }
}
