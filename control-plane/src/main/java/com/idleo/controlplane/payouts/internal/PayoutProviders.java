package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.Markets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** The payout providers built into this server, each market's chosen by {@link Markets} (ADR 0066). */
@Component
class PayoutProviders {

    private final Map<Markets.PayoutBy, PayoutProvider> providers = new EnumMap<>(Markets.PayoutBy.class);

    PayoutProviders(List<PayoutProvider> built) {
        built.forEach(provider -> providers.put(provider.by(), provider));
    }

    /** The provider a market names; none where nobody pays its hosts. */
    Optional<PayoutProvider> find(Markets.PayoutBy by) {
        return Optional.ofNullable(providers.get(by));
    }

    /** The provider a payout was made through. */
    PayoutProvider of(Markets.PayoutBy by) {
        return find(by).orElseThrow(() -> new IllegalStateException("no payout provider " + by.code()));
    }

    /** Whether payouts through it are on here: it's built in, and its keys are set. */
    boolean enabled(Markets.PayoutBy by) {
        return find(by).map(PayoutProvider::enabled).orElse(false);
    }

    /** Those whose keys are set here, RazorpayX first. */
    List<PayoutProvider> enabled() {
        return providers.values().stream().filter(PayoutProvider::enabled).toList();
    }
}
