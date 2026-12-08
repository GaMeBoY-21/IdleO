package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.MarketRequirement;
import com.idleo.controlplane.Markets;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** A country opens for hosting only once whoever pays its hosts is set up on this server (ADR 0066). */
@Component
class PayoutRequirement implements MarketRequirement {

    private final PayoutProviders providers;

    PayoutRequirement(PayoutProviders providers) {
        this.providers = providers;
    }

    @Override
    public Optional<String> missing(Markets.Market market, boolean hosting) {
        if (!hosting) {
            return Optional.empty();
        }
        var provider = providers.find(market.payoutProvider()).orElse(null);
        if (provider == null) {
            return Optional.empty();
        }
        if (!provider.pays(market)) {
            return Optional.of(provider.title() + " doesn't pay hosts there.");
        }
        return provider.enabled() ? Optional.empty() : Optional.of(provider.title() + "'s keys aren't set.");
    }
}
