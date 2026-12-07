package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Money;
import java.util.Currency;
import java.util.UUID;

/** A renter's wallet, as cached from the ledger: all of it in their account's currency. */
record WalletBalance(UUID userId, Money balance, Money reserved) {

    static WalletBalance empty(UUID userId, Currency currency) {
        return new WalletBalance(userId, Money.zero(currency), Money.zero(currency));
    }

    /** What the renter can still spend or reserve. */
    Money available() {
        return balance.minus(reserved);
    }
}
