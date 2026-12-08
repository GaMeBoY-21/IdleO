package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/** India's (ADR 0039): GST as {@link Gst} works it out, inside what's paid, and the state that decides its parts. */
@Component
class IndiaTaxRules implements TaxRules {

    private final Gst gst;
    private final BillingDetails details;

    IndiaTaxRules(Gst gst, BillingDetails details) {
        this.gst = gst;
        this.details = details;
    }

    @Override
    public Markets.TaxBy by() {
        return Markets.TaxBy.INDIA;
    }

    @Override
    public void requireDetails(UUID userId) {
        details.required(userId);
    }

    @Override
    public boolean addedByProvider() {
        return false;
    }

    /**
     * {@code per_topup} (ADR 0039): the top-up's tax invoice makes the GST inside what was paid owed now, against the lot
     * it bought, whose credit carries it as it's spent.
     */
    @Override
    public List<LedgerEntry> bought(UUID userId, CreditLot lot, Money credit, Money added) {
        var entries = new ArrayList<LedgerEntry>();
        var tax = gst.perTopUp() ? gst.taxInside(credit) : credit.none();
        if (tax.isPositive()) {
            entries.add(new LedgerEntry(Account.GST_ON_UNUSED_CREDIT, null, tax, Direction.DEBIT, lot.id()));
            entries.addAll(gst.owed(userId, tax, true));
        }
        return entries;
    }

    @Override
    public Document document(TopUps.TopUp topUp, PaymentProvider.@Nullable Buyer buyer) {
        var settings = gst.settings();
        boolean taxInvoice = settings.mode() == LegalSettings.InvoiceMode.PER_TOPUP && settings.registered();
        var tax = taxInvoice ? gst.split(topUp.userId(), gst.taxInside(topUp.amount())) : Gst.Split.NONE;
        return new Document(
                taxInvoice ? Invoices.Kind.TAX_INVOICE : Invoices.Kind.RECEIPT,
                Invoices.Totals.india(topUp.amount().minus(tax.total()), tax),
                settings.mode() == LegalSettings.InvoiceMode.MONTHLY_USAGE && settings.registered()
                        ? "IdleO credit, prepaid; GST is invoiced each month on the credit used"
                        : "IdleO credit, prepaid, for GPU compute on IdleO only");
    }

    @Override
    public void parties(ObjectNode document, UUID userId, PaymentProvider.@Nullable Buyer ignored) {
        var settings = gst.settings();
        if (!settings.registered()) {
            document.put("notice", Invoices.NOT_A_TAX_INVOICE);
        }
        var seller = document.putObject("seller");
        seller.put("name", settings.legalName().isBlank() ? "IdleO" : settings.legalName());
        seller.put("address", settings.address());
        seller.put("gstin", settings.registered() ? settings.gstin() : null);
        seller.put("stateCode", settings.stateCode());
        seller.put("state", GstStates.name(settings.stateCode()).orElse(""));
        var given = details.of(userId);
        var buyer = document.putObject("buyer");
        buyer.put("accountId", userId.toString());
        buyer.put(
                "businessName", given.map(BillingDetails.Details::businessName).orElse(null));
        buyer.put("gstin", given.map(BillingDetails.Details::gstin).orElse(null));
        var place = gst.stateOf(userId);
        buyer.put("stateCode", place);
        buyer.put("state", GstStates.name(place).orElse(""));
        document.put("placeOfSupply", place + " " + GstStates.name(place).orElse(""));
    }
}
