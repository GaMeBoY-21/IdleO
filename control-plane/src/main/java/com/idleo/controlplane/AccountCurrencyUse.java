package com.idleo.controlplane;

import java.util.Currency;
import java.util.Optional;
import java.util.UUID;

/**
 * A module that holds money in an account's currency (ADR 0066). An account's currency changes only while no module holds
 * any: credit, holds, earnings and open payouts stay in the currency they were made in.
 */
public interface AccountCurrencyUse {

    /** Why the account can't move to another currency now, in words for its person; empty when it can. */
    Optional<String> inUse(UUID userId);

    /** The account's currency is {@code currency} from now on; runs in the change's transaction. */
    default void changed(UUID userId, Currency currency) {}
}
