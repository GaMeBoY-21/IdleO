package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/** A market where no tax is owed on credit (ADR 0066): a receipt, as elsewhere outside India, with no tax on it. */
@Component
class NoTaxRules implements TaxRules {

    private final ProviderTaxRules elsewhere;

    NoTaxRules(ProviderTaxRules elsewhere) {
        this.elsewhere = elsewhere;
    }

    @Override
    public Markets.TaxBy by() {
        return Markets.TaxBy.NONE;
    }

    @Override
    public void requireDetails(UUID userId) {}

    @Override
    public boolean addedByProvider() {
        return false;
    }

    /** Anything a provider added is still owed to someone: it's never ours. */
    @Override
    public List<LedgerEntry> bought(UUID userId, CreditLot lot, Money credit, Money added) {
        return elsewhere.bought(userId, lot, credit, added);
    }

    @Override
    public Document document(TopUps.TopUp topUp, PaymentProvider.@Nullable Buyer buyer) {
        return elsewhere.document(topUp, buyer);
    }

    @Override
    public void parties(ObjectNode document, UUID userId, PaymentProvider.@Nullable Buyer buyer) {
        elsewhere.parties(document, userId, buyer);
    }
}
