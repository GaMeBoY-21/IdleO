package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.MarketRequirement;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.ResumeRequirement;
import com.idleo.controlplane.billing.LiveMoney;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * A country opens for hosting only once whoever pays its hosts is set up on this server (ADR 0066), or with payouts off:
 * with no keys for its provider, it opens only while payouts are paused, and payouts can't run again until the keys are
 * set. Hosts' earnings are still recorded, and paid once they are.
 */
@Component
class PayoutRequirement implements MarketRequirement, ResumeRequirement {

    private final PayoutProviders providers;
    private final Markets markets;
    private final Flags flags;
    private final LiveMoney liveMoney;

    PayoutRequirement(PayoutProviders providers, Markets markets, Flags flags, LiveMoney liveMoney) {
        this.providers = providers;
        this.markets = markets;
        this.flags = flags;
        this.liveMoney = liveMoney;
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
        if (provider.enabled() || flags.paused(Flag.PAYOUTS_SEND)) {
            return Optional.empty();
        }
        return Optional.of(provider.title() + "'s keys aren't set: pause payouts to open it with payouts off.");
    }

    @Override
    public Optional<String> limit(Markets.Market market, boolean hosting) {
        return !hosting || withoutKeys(market).isEmpty() ? Optional.empty() : Optional.of("Payouts off");
    }

    @Override
    public Optional<String> missing(Flag flag) {
        if (flag != Flag.PAYOUTS_SEND) {
            return Optional.empty();
        }
        var unapproved = providers.enabled().stream().anyMatch(provider -> provider.live())
                ? liveMoney.missing(LiveMoney.Way.PAYOUTS)
                : Optional.<String>empty();
        if (unapproved.isPresent()) {
            return unapproved.map(why -> "Payouts stay paused. " + why);
        }
        return markets.all().stream()
                .filter(Markets.Market::hosting)
                .flatMap(market -> withoutKeys(market).stream())
                .findFirst()
                .map(provider -> "Payouts stay paused until " + provider.title()
                        + "'s keys are set: a country is open with payouts off.");
    }

    /** The provider that pays the country's hosts, when it's one with no keys on this server. */
    private Optional<PayoutProvider> withoutKeys(Markets.Market market) {
        return providers.find(market.payoutProvider()).filter(provider -> !provider.enabled());
    }
}
