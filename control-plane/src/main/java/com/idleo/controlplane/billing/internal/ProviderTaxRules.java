package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Countries;
import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * Everywhere Stripe Tax works the tax out (ADR 0066): VAT, GST or sales tax, by the address and tax ID the person gives on
 * Stripe's page, added to the credit and owed at once in {@code sales_tax}. It's a tax invoice where we're registered
 * ({@link TaxRegistrations}), and a receipt elsewhere.
 */
@Component
@EnableConfigurationProperties(TaxRegistrations.class)
class ProviderTaxRules implements TaxRules {

    private final LegalSettings legal;
    private final TaxRegistrations registrations;

    ProviderTaxRules(LegalSettings legal, TaxRegistrations registrations) {
        this.legal = legal;
        this.registrations = registrations;
    }

    @Override
    public Markets.TaxBy by() {
        return Markets.TaxBy.STRIPE_TAX;
    }

    /** Stripe asks for them on its page. */
    @Override
    public void requireDetails(UUID userId) {}

    @Override
    public boolean addedByProvider() {
        return true;
    }

    @Override
    public List<LedgerEntry> bought(UUID userId, CreditLot lot, Money credit, Money added) {
        return added.isPositive() ? List.of(LedgerEntry.credit(Account.SALES_TAX, null, added)) : List.of();
    }

    @Override
    public Document document(TopUps.TopUp topUp, PaymentProvider.@Nullable Buyer buyer) {
        var country = buyer == null ? null : buyer.country();
        return new Document(
                country != null && registrations.of(country).isPresent()
                        ? Invoices.Kind.TAX_INVOICE
                        : Invoices.Kind.RECEIPT,
                Invoices.Totals.elsewhere(topUp.amount(), topUp.tax()),
                "IdleO credit, prepaid, for GPU compute on IdleO only");
    }

    @Override
    public void parties(ObjectNode document, UUID userId, PaymentProvider.@Nullable Buyer who) {
        var country = who == null ? null : who.country();
        var seller = document.putObject("seller");
        seller.put(
                "name",
                legal.invoicing().legalName().isBlank()
                        ? "IdleO"
                        : legal.invoicing().legalName());
        seller.put("address", legal.invoicing().address());
        seller.put("taxId", country == null ? null : registrations.of(country).orElse(null));
        var buyer = document.putObject("buyer");
        buyer.put("accountId", userId.toString());
        document.put("taxName", taxName(country));
        if (who == null) {
            return;
        }
        buyer.put("name", who.name());
        buyer.put("address", String.join("\n", who.address()));
        buyer.put("country", country == null ? null : Countries.name(country, Locale.ENGLISH));
        buyer.put("taxId", who.taxId());
    }

    /** What the tax is called where it's owed. */
    static String taxName(@Nullable String country) {
        return switch (country == null ? "" : country) {
            case "US" -> "Sales tax";
            case "AU", "NZ", "SG", "MY" -> "GST";
            case "CA" -> "GST/HST";
            case "JP" -> "Consumption tax";
            case "" -> "Tax";
            default -> "VAT";
        };
    }
}
