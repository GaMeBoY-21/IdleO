package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.Paise;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Whose tax rules a renter's credit follows: their market's (ADR 0066). */
@Component
class Taxes {

    private final Map<Markets.TaxBy, TaxRules> rules = new EnumMap<>(Markets.TaxBy.class);
    private final AccountProfiles profiles;
    private final Markets markets;

    Taxes(List<TaxRules> built, AccountProfiles profiles, Markets markets) {
        built.forEach(one -> rules.put(one.by(), one));
        this.profiles = profiles;
        this.markets = markets;
    }

    /**
     * The rules for money of theirs in this currency. Rupees are India's alone, so they always follow India's, whatever
     * the market says since; money in another currency never does.
     */
    TaxRules of(UUID userId, Money money) {
        if (money.currency().equals(Paise.INR)) {
            return rule(Markets.TaxBy.INDIA);
        }
        var by = markets.of(profiles.of(userId).country()).taxRules();
        return rule(by == Markets.TaxBy.INDIA ? Markets.TaxBy.NONE : by);
    }

    private TaxRules rule(Markets.TaxBy by) {
        var found = rules.get(by);
        if (found == null) {
            throw new IllegalStateException("no tax rules " + by.code());
        }
        return found;
    }
}
