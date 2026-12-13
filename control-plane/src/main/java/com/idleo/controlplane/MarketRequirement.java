package com.idleo.controlplane;

import java.util.Optional;

/**
 * Something a country needs before it opens (ADR 0066), which the module that provides it checks: its payment provider's
 * account, its payouts, its tax rules, its exchange rate. The markets module asks every one before it lets a country open.
 */
public interface MarketRequirement {

    /** What's missing for people in {@code market} to rent, or to host, in a sentence for an admin; empty when nothing is. */
    Optional<String> missing(Markets.Market market, boolean hosting);

    /**
     * What people in {@code market} go without while it's open to rent, or to host, without everything this module
     * provides there, in a few words for the console ("Free credit only"); empty when they go without nothing.
     */
    default Optional<String> limit(Markets.Market market, boolean hosting) {
        return Optional.empty();
    }
}
