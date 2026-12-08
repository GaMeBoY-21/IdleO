package com.idleo.controlplane;

import java.util.Currency;
import java.util.List;
import java.util.Locale;

/**
 * How IdleO works in each country (ADR 0066): the one place a country is open or not, and what it uses there. The markets
 * module keeps it; every other module asks here, at the moment it matters, and never keeps a country's rules itself.
 */
public interface Markets {

    /**
     * One country.
     *
     * @param country ISO 3166-1 alpha-2
     * @param renting whether people there may rent, and {@code hosting} whether they may host
     * @param currency what an account there pays and is paid in
     * @param paymentProvider who takes payments, and {@code payoutProvider} who pays hosts; none where nobody does yet
     * @param legalTexts which set of legal pages applies ({@code legal.texts})
     */
    record Market(
            String country,
            boolean renting,
            boolean hosting,
            Currency currency,
            PaymentBy paymentProvider,
            PayoutBy payoutProvider,
            TaxBy taxRules,
            Locale language,
            String legalTexts) {

        public boolean open() {
            return renting || hosting;
        }
    }

    /** Who takes a market's payments. */
    enum PaymentBy {
        NONE,
        RAZORPAY,
        STRIPE;

        public String code() {
            return Markets.code(this);
        }
    }

    /** Who pays a market's hosts, and checks who they are. */
    enum PayoutBy {
        NONE,
        RAZORPAYX,
        STRIPE_CONNECT;

        public String code() {
            return Markets.code(this);
        }
    }

    /** Whose tax rules a market has. */
    enum TaxBy {
        NONE,
        INDIA,
        STRIPE_TAX;

        public String code() {
            return Markets.code(this);
        }
    }

    private static String code(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /** A provider or rule from its code in the database and the API, {@code stripe-connect}. */
    static <E extends Enum<E>> E of(Class<E> kind, String code) {
        return Enum.valueOf(kind, code.toUpperCase(Locale.ROOT).replace('-', '_'));
    }

    /** The country's market; every ISO country has one. Throws {@link IllegalArgumentException} for anything else. */
    Market of(String country);

    /** Every country's, by code. */
    List<Market> all();

    /** Refuses with country-not-open when people in {@code country} may not rent. */
    default void requireRenting(String country) {
        if (!of(country).renting()) {
            throw notOpen(country);
        }
    }

    /** Refuses with country-not-open when people in {@code country} may not host. */
    default void requireHosting(String country) {
        var market = of(country);
        if (!market.hosting()) {
            if (market.payoutProvider() == PayoutBy.NONE) {
                throw ApiProblem.of(
                        Problem.COUNTRY_NOT_OPEN,
                        "Nobody we work with can pay hosts in " + Countries.name(country, Locale.ENGLISH)
                                + " yet, so a laptop there can't be listed.");
            }
            throw notOpen(country);
        }
    }

    static ApiProblem notOpen(String country) {
        return ApiProblem.of(
                Problem.COUNTRY_NOT_OPEN, "IdleO isn't open in " + Countries.name(country, Locale.ENGLISH) + " yet.");
    }
}
