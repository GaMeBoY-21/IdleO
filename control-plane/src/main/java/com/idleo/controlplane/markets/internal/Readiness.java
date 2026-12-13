package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.LegalTexts;
import com.idleo.controlplane.MarketRequirement;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.identity.Side;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * What a country still needs before it opens (ADR 0066): what this module knows itself, and what each module that provides
 * something there says ({@link MarketRequirement}). The console shows it beside the switch, and opening asks it again.
 */
@Component
@EnableConfigurationProperties(LegalTexts.class)
class Readiness {

    private final LegalTexts texts;
    private final ObjectProvider<MarketRequirement> requirements;

    Readiness(LegalTexts texts, ObjectProvider<MarketRequirement> requirements) {
        this.texts = texts;
        this.requirements = requirements;
    }

    /** Every sentence an admin has to deal with first; empty when it can open. */
    List<String> missing(Markets.Market market, Side side) {
        if (Sanctions.COUNTRIES.contains(market.country())) {
            return List.of("It's under comprehensive sanctions, so it can never be opened.");
        }
        boolean hosting = side == Side.HOSTING;
        var missing = new ArrayList<String>();
        if (!hosting && market.paymentProvider() == Markets.PaymentBy.NONE) {
            missing.add("No payment provider takes payments there.");
        }
        if (hosting && market.payoutProvider() == Markets.PayoutBy.NONE) {
            missing.add("No payout provider pays hosts there.");
        }
        if (!hosting && market.taxRules() == Markets.TaxBy.NONE) {
            missing.add("It has no tax rules.");
        }
        texts.set(market.legalTexts())
                .ifPresentOrElse(
                        set -> {
                            if (set.draft()) {
                                missing.add("Its legal texts are still drafts.");
                            }
                        },
                        () -> missing.add("It has no legal texts."));
        requirements.orderedStream().forEach(one -> one.missing(market, hosting).ifPresent(missing::add));
        return List.copyOf(missing);
    }

    /** What people go without on the sides the country is open for, such as "Free credit only"; empty for neither. */
    List<String> limits(Markets.Market market) {
        var limits = new ArrayList<String>();
        for (boolean hosting : new boolean[] {false, true}) {
            if (hosting ? market.hosting() : market.renting()) {
                requirements
                        .orderedStream()
                        .forEach(one -> one.limit(market, hosting).ifPresent(limits::add));
            }
        }
        return List.copyOf(limits);
    }
}
