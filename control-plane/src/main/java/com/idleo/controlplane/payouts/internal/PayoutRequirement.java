package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.MarketRequirement;
import com.idleo.controlplane.Markets;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** A country opens for hosting only once whoever pays its hosts is set up on this server (ADR 0066). */
@Component
class PayoutRequirement implements MarketRequirement {

    private final RazorpayXProperties razorpayx;

    PayoutRequirement(RazorpayXProperties razorpayx) {
        this.razorpayx = razorpayx;
    }

    @Override
    public Optional<String> missing(Markets.Market market, boolean hosting) {
        if (!hosting) {
            return Optional.empty();
        }
        return switch (market.payoutProvider()) {
            case NONE -> Optional.empty();
            case RAZORPAYX ->
                !market.country().equals("IN")
                        ? Optional.of("RazorpayX pays hosts in India only.")
                        : razorpayx.enabled() ? Optional.empty() : Optional.of("RazorpayX's keys aren't set.");
            case STRIPE_CONNECT -> Optional.of("Payouts through Stripe Connect aren't built yet.");
        };
    }
}
