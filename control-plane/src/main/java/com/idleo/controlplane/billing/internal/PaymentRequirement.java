package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.MarketRequirement;
import com.idleo.controlplane.Markets;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** A country opens for renting only once whoever takes its payments is set up on this server (ADR 0066). */
@Component
class PaymentRequirement implements MarketRequirement {

    private final RazorpayProperties razorpay;

    PaymentRequirement(RazorpayProperties razorpay) {
        this.razorpay = razorpay;
    }

    @Override
    public Optional<String> missing(Markets.Market market, boolean hosting) {
        if (hosting) {
            return Optional.empty();
        }
        return switch (market.paymentProvider()) {
            case NONE -> Optional.empty();
            case RAZORPAY ->
                !market.country().equals("IN")
                        ? Optional.of("Razorpay takes payments in India only.")
                        : razorpay.enabled() ? Optional.empty() : Optional.of("Razorpay's keys aren't set.");
            case STRIPE -> Optional.of("Payments through Stripe aren't built yet.");
        };
    }
}
