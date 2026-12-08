package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Money;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One ledger transaction, balanced in each of its currencies. {@code txnId} is derived from what caused it, so posting the same
 * cause again changes nothing (ADR 0014); {@code refType} and {@code refId} name that cause.
 *
 * <p>It's in one currency unless it carries {@code conversions} (ADR 0066): each says what {@code fx_clearing} is credited
 * in one currency and debited in another, and the locked quote whose rate that is.
 */
record LedgerTransaction(
        UUID txnId, String refType, UUID refId, List<LedgerEntry> entries, List<Conversion> conversions) {

    /**
     * A conversion: {@code fx_clearing} credited {@code credited} and debited {@code debited}, at a quote's rate, or at the rate a
     * payment provider settled at.
     */
    record Conversion(@Nullable UUID quoteId, @Nullable String settlementId, Money credited, Money debited) {

        Conversion {
            if ((quoteId == null) == (settlementId == null)) {
                throw new IllegalArgumentException("a conversion is at a quote's rate or a settlement's");
            }
        }

        Conversion(UUID quoteId, Money credited, Money debited) {
            this(quoteId, null, credited, debited);
        }

        static Conversion bySettlement(String settlementId, Money credited, Money debited) {
            return new Conversion(null, settlementId, credited, debited);
        }
    }

    LedgerTransaction {
        entries = List.copyOf(entries);
        conversions = List.copyOf(conversions);
    }

    /** A transaction in one currency. */
    LedgerTransaction(UUID txnId, String refType, UUID refId, List<LedgerEntry> entries) {
        this(txnId, refType, refId, entries, List.of());
    }
}
