package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Paise;
import java.time.LocalDate;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Razorpay's settlements (ADR 0055): a day's, India's, with every item they carried from the combined settlement reconciliation
 * report. A fee is expected up to {@code billing.settlements.fee-basis-points}, with GST at {@code
 * billing.settlements.fee-tax-basis-points} on it.
 */
@Component
class RazorpaySettlementSource implements SettlementSource {

    private final RazorpayClient razorpay;
    private final RazorpayProperties settings;
    private final long feeBasisPoints;
    private final long feeTaxBasisPoints;

    RazorpaySettlementSource(
            RazorpayClient razorpay,
            RazorpayProperties settings,
            @Value("${billing.settlements.fee-basis-points}") long feeBasisPoints,
            @Value("${billing.settlements.fee-tax-basis-points}") long feeTaxBasisPoints) {
        this.razorpay = razorpay;
        this.settings = settings;
        this.feeBasisPoints = feeBasisPoints;
        this.feeTaxBasisPoints = feeTaxBasisPoints;
    }

    @Override
    public Markets.PaymentBy by() {
        return Markets.PaymentBy.RAZORPAY;
    }

    @Override
    public String title() {
        return "Razorpay";
    }

    @Override
    public boolean enabled() {
        return settings.enabled();
    }

    @Override
    public List<Settled> settled(LocalDate day) {
        var settlements = razorpay.settlements(
                day.atStartOfDay(Periods.INDIA).toInstant(),
                day.plusDays(1).atStartOfDay(Periods.INDIA).toInstant());
        var items = razorpay.settlementItems(day);
        return settlements.stream()
                .map(settlement -> new Settled(
                        settlement.id(),
                        Paise.of(settlement.amountPaise()),
                        settlement.feesPaise(),
                        settlement.taxPaise(),
                        settlement.status(),
                        settlement.utr(),
                        settlement.createdAt(),
                        true,
                        items.stream()
                                .filter(item -> settlement.id().equals(item.settlementId()))
                                .map(RazorpaySettlementSource::carried)
                                .toList()))
                .toList();
    }

    /** Anything Razorpay adds later is kept as an adjustment, which never matches by itself. */
    private static Carried carried(RazorpayClient.SettlementItem item) {
        var what = switch (item.type()) {
            case "payment" -> What.PAYMENT;
            case "refund" -> What.REFUND;
            case "adjustment" -> What.LOST;
            default -> What.OTHER;
        };
        return new Carried(
                what,
                item.entityId(),
                what == What.LOST ? item.paymentId() : item.entityId(),
                item.creditPaise(),
                item.debitPaise(),
                item.feePaise(),
                item.taxPaise(),
                null);
    }

    /** A payment's fee and its tax are no more than we expect, a paisa either way for rounding. */
    @Override
    public boolean feeExpected(Carried item, String currency) {
        if (item.what() != What.PAYMENT) {
            return true;
        }
        long fee = Math.round(item.credit() * feeBasisPoints / 10_000.0);
        long tax = Math.round(item.fee() * feeTaxBasisPoints / 10_000.0);
        return item.fee() <= fee + 1 && item.tax() <= tax + 1;
    }
}
