package com.idleo.controlplane;

import com.idleo.controlplane.sessions.HostsIn;
import com.idleo.controlplane.sessions.RenterTerms;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Prices, rates and terms for tests (ADR 0066). */
public final class TestRates {

    public static final UUID QUOTE = UUID.fromString("00000000-0000-7000-8000-0000000000fa");

    private TestRates() {}

    /** A price in whole paise a minute, as most tests think of one. */
    public static HourlyPrice inr(int paisePerMinute) {
        return HourlyPrice.ofPaisePerMinute(paisePerMinute);
    }

    /** No rates: everything stays in one currency. */
    public static ExchangeRates none() {
        return new ExchangeRates() {
            @Override
            public Quote current(Currency currency) {
                return new Quote(null, currency, 0, null, null, Map.of());
            }

            @Override
            public Optional<Quote> quote(UUID id) {
                return Optional.empty();
            }
        };
    }

    /** One euro is $1.10, ₹95.00, ¥160 or 0.415 Bahraini dinars, and our margin 2%. */
    public static ExchangeRates.Quote quote(String currency) {
        return new ExchangeRates.Quote(
                QUOTE,
                Currency.getInstance(currency),
                200,
                LocalDate.parse("2026-12-04"),
                "test",
                Map.of(
                        "EUR", new BigDecimal("100"),
                        "USD", new BigDecimal("110"),
                        "INR", new BigDecimal("9500"),
                        "JPY", new BigDecimal("160"),
                        "BHD", new BigDecimal("415")));
    }

    /** A renter in India paying in INR, with hosts anywhere and no rates. */
    public static RenterTerms india() {
        return new RenterTerms(none().current(Paise.INR), HostsIn.ANYWHERE, "IN");
    }
}
