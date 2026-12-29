package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.MarketRequirement;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.ResumeRequirement;
import com.idleo.controlplane.billing.LiveMoney;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * A country opens for renting only once whoever takes its payments is set up on this server (ADR 0066), or on free credit
 * only: with no keys for its provider, it opens only while top-ups are paused, and top-ups can't run again until the keys
 * are set, so nobody is ever asked to pay where nothing can take the money.
 */
@Component
class PaymentRequirement implements MarketRequirement, ResumeRequirement {

    private final PaymentProviders providers;
    private final Markets markets;
    private final Flags flags;
    private final LiveMoney liveMoney;

    PaymentRequirement(PaymentProviders providers, Markets markets, Flags flags, LiveMoney liveMoney) {
        this.providers = providers;
        this.markets = markets;
        this.flags = flags;
        this.liveMoney = liveMoney;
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
        if (provider.enabled() || flags.paused(Flag.TOPUPS)) {
            return Optional.empty();
        }
        return Optional.of(provider.title() + "'s keys aren't set: pause top-ups to open it on free credit only.");
    }

    @Override
    public Optional<String> limit(Markets.Market market, boolean hosting) {
        return hosting || withoutKeys(market).isEmpty() ? Optional.empty() : Optional.of("Free credit only");
    }

    @Override
    public Optional<String> missing(Flag flag) {
        if (flag != Flag.TOPUPS) {
            return Optional.empty();
        }
        var unapproved = providers.enabled().stream().anyMatch(provider -> provider.live())
                ? liveMoney.missing(LiveMoney.Way.PAYMENTS)
                : Optional.<String>empty();
        if (unapproved.isPresent()) {
            return unapproved.map(why -> "Top-ups stay paused. " + why);
        }
        return markets.all().stream()
                .filter(Markets.Market::renting)
                .flatMap(market -> withoutKeys(market).stream())
                .findFirst()
                .map(provider -> "Top-ups stay paused until " + provider.title()
                        + "'s keys are set: a country is open on free credit only.");
    }

    /** The provider that takes the country's payments, when it's one with no keys on this server. */
    private Optional<PaymentProvider> withoutKeys(Markets.Market market) {
        return providers.find(market.paymentProvider()).filter(provider -> !provider.enabled());
    }
}
