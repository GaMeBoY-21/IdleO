package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.Money;
import java.util.List;
import java.util.UUID;

/**
 * One ledger transaction, balanced in each of its currencies. {@code txnId} is derived from what caused it, so posting the same
 * cause again changes nothing (ADR 0014); {@code refType} and {@code refId} name that cause.
 *
 * <p>It's in one currency unless it carries {@code conversions} (ADR 0066): each says what {@code fx_clearing} is credited
 * in one currency and debited in another, and the locked quote whose rate that is.
 */
record LedgerTransaction(
        UUID txnId, String refType, UUID refId, List<LedgerEntry> entries, List<Conversion> conversions) {

    /** A conversion at a quote's rate: {@code fx_clearing} credited {@code credited} and debited {@code debited}. */
    record Conversion(UUID quoteId, Money credited, Money debited) {}

    LedgerTransaction {
        entries = List.copyOf(entries);
        conversions = List.copyOf(conversions);
    }

    /** A transaction in one currency. */
    LedgerTransaction(UUID txnId, String refType, UUID refId, List<LedgerEntry> entries) {
        this(txnId, refType, refId, entries, List.of());
    }
}
