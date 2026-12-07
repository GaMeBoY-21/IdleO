package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.LegalTexts;
import com.idleo.controlplane.Markets;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * The part of ProductionSettingsGuard that needs the database (ADR 0066): the prod profile refuses to start while a country
 * is open on legal texts that are missing or drafts, since people there would be agreeing to placeholders.
 */
@Component
@Profile("prod & !ops")
class OpenMarketsGuard implements SmartInitializingSingleton {

    private final Markets markets;
    private final LegalTexts texts;

    OpenMarketsGuard(Markets markets, LegalTexts texts) {
        this.markets = markets;
        this.texts = texts;
    }

    @Override
    public void afterSingletonsInstantiated() {
        check(markets, texts);
    }

    static void check(Markets markets, LegalTexts texts) {
        var onDrafts = markets.all().stream()
                .filter(Markets.Market::open)
                .filter(market -> texts.set(market.legalTexts())
                        .map(LegalTexts.TextSet::draft)
                        .orElse(true))
                .map(Markets.Market::country)
                .toList();
        if (!onDrafts.isEmpty()) {
            throw new IllegalStateException(
                    "Refusing to start the prod profile: these open countries' legal texts are drafts: " + onDrafts);
        }
    }
}
