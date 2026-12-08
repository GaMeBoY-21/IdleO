package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.MarketRequirement;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** A country opens for renting only once whoever takes its payments is set up on this server (ADR 0066). */
@Component
class PaymentRequirement implements MarketRequirement {

    private final PaymentProviders providers;

    PaymentRequirement(PaymentProviders providers) {
        this.providers = providers;
    }

    @Override
    public Optional<String> missing(Markets.Market market, boolean hosting) {
        if (hosting) {
            return Optional.empty();
        }
        var provider = providers.find(market.paymentProvider()).orElse(null);
        if (provider == null) {
            return Optional.empty();
        }
        if (!provider.takes(Money.zero(market.currency()))) {
            return Optional.of(provider.title() + " doesn't take " + market.currency() + " payments.");
        }
        return provider.enabled() ? Optional.empty() : Optional.of(provider.title() + "'s keys aren't set.");
    }
}
