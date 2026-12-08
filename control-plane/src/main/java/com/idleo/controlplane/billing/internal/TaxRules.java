package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.node.ObjectNode;

/**
 * A market's tax on the credit its renters buy (ADR 0066), one implementation for each {@link Markets.TaxBy}: India's GST,
 * the tax Stripe Tax adds elsewhere, or none. Credit is taxed as it's bought everywhere but India's monthly mode, so what
 * a session costs is the price and, in India, its GST ({@link Gst}).
 */
interface TaxRules {

    Markets.TaxBy by();

    /** Refuses a top-up until the person has given what their tax needs. */
    void requireDetails(UUID userId);

    /** Whether the payment provider works the tax out and adds it on top as the person pays. */
    boolean addedByProvider();

    /** The entries, beside the credit's own, that make the tax on a top-up owed; {@code added} is what the provider added. */
    List<LedgerEntry> bought(UUID userId, CreditLot lot, Money credit, Money added);

    /** The document a top-up gets and its amounts. */
    Document document(TopUps.TopUp topUp, PaymentProvider.@Nullable Buyer buyer);

    /** Writes who sold and who bought, as the market's invoices must name them. */
    void parties(ObjectNode document, UUID userId, PaymentProvider.@Nullable Buyer buyer);

    record Document(Invoices.Kind kind, Invoices.Totals totals, String line) {}
}
