package com.idleo.controlplane;

import java.time.ZoneId;
import java.util.Currency;
import java.util.Locale;

/**
 * Where an account is and how it reads (ADR 0066): its country (ISO 3166-1 alpha-2), the currency of its wallet and its
 * earnings, its language and its time zone. Every screen, email and document about the account is written from these.
 */
public record AccountProfile(String country, Currency currency, Locale language, ZoneId zone) {

    /** Every account from before there were countries, and one whose person hasn't said yet. */
    public static final AccountProfile INDIA =
            new AccountProfile("IN", Paise.INR, Locale.ENGLISH, ZoneId.of("Asia/Kolkata"));

    public String currencyCode() {
        return currency.getCurrencyCode();
    }

    public boolean inIndia() {
        return country.equals("IN");
    }

    /** Nothing, in the account's currency. */
    public Money none() {
        return Money.zero(currency);
    }

    /** An amount in the account's currency. */
    public Money money(long minorUnits) {
        return Money.of(minorUnits, currency);
    }
}
