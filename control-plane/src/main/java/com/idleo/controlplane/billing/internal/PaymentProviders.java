package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Markets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** The payment providers built into this server, each market's chosen by {@link Markets} (ADR 0066). */
@Component
class PaymentProviders {

    private final Map<Markets.PaymentBy, PaymentProvider> providers = new EnumMap<>(Markets.PaymentBy.class);

    PaymentProviders(List<PaymentProvider> built) {
        built.forEach(provider -> providers.put(provider.by(), provider));
    }

    /** The provider a market names; none where nobody takes its payments. */
    Optional<PaymentProvider> find(Markets.PaymentBy by) {
        return Optional.ofNullable(providers.get(by));
    }

    /** The provider a payment was made through. */
    PaymentProvider of(Markets.PaymentBy by) {
        return find(by).orElseThrow(() -> new IllegalStateException("no payment provider " + by.code()));
    }

    /** Those whose keys are set here, Razorpay first. */
    List<PaymentProvider> enabled() {
        return providers.values().stream().filter(PaymentProvider::enabled).toList();
    }
}
