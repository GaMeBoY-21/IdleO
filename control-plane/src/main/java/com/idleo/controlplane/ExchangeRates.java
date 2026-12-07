package com.idleo.controlplane;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Reference exchange rates and the quotes made from them (ADR 0066), which the billing module keeps. A quote is one day's
 * rates with our margin, for renters paying in one currency; a booking locks one, and everything about the session converts
 * at it.
 */
public interface ExchangeRates {

    /**
     * @param id the quote, as conversions name it; null when there are no rates, so it converts nothing
     * @param currency what the renter pays in
     * @param marginBasisPoints our margin on a price in another currency: 200 is 2%
     * @param asOf the day of its rates, and {@code source} who published them; null with no rates
     * @param minorPerEur how many of each currency's minor units one euro is
     */
    record Quote(
            @Nullable UUID id,
            Currency currency,
            int marginBasisPoints,
            @Nullable LocalDate asOf,
            @Nullable String source,
            Map<String, BigDecimal> minorPerEur) {

        public Quote {
            minorPerEur = Map.copyOf(minorPerEur);
        }

        /** Whether a price in {@code other} can be shown and charged in the renter's currency. */
        public boolean covers(Currency other) {
            return other.equals(currency)
                    || (id != null
                            && minorPerEur.containsKey(other.getCurrencyCode())
                            && minorPerEur.containsKey(currency.getCurrencyCode()));
        }

        /**
         * A host's price in the renter's currency, margin and all, rounded up to the minor unit an hour: the price the
         * renter sees is the one they're charged. A price already in their currency is itself.
         */
        public HourlyPrice forRenter(HourlyPrice host) {
            if (host.currency().equals(currency)) {
                return host;
            }
            var exact = BigDecimal.valueOf(host.perHour().minorUnits())
                    .multiply(rate(currency))
                    .multiply(BigDecimal.valueOf(10_000L + marginBasisPoints))
                    .divide(rate(host.currency()).multiply(BigDecimal.valueOf(10_000)), 0, RoundingMode.CEILING);
            return new HourlyPrice(Money.of(exact.longValueExact(), currency));
        }

        /** {@code money} in {@code to} at the reference rate, without our margin, rounded half up. */
        public Money convert(Money money, Currency to) {
            return convert(money, to, RoundingMode.HALF_UP);
        }

        public Money convert(Money money, Currency to, RoundingMode rounding) {
            if (money.currency().equals(to)) {
                return money;
            }
            return Money.of(
                    BigDecimal.valueOf(money.minorUnits())
                            .multiply(rate(to))
                            .divide(rate(money.currency()), 0, rounding)
                            .longValueExact(),
                    to);
        }

        private BigDecimal rate(Currency of) {
            var rate = minorPerEur.get(of.getCurrencyCode());
            if (rate == null) {
                throw new IllegalStateException("quote " + id + " has no rate for " + of.getCurrencyCode());
            }
            return rate;
        }
    }

    /** The quote a renter paying in {@code currency} gets now. */
    Quote current(Currency currency);

    /** A quote locked earlier. */
    Optional<Quote> quote(UUID id);

    /**
     * A limit or a figure set in one currency, in another, at the newest reference rate: for limits the settings give in INR.
     *
     * @throws IllegalStateException with no rate between the two, so a limit that can't be worked out is never waved through
     */
    default Money equivalent(Money money, Currency to) {
        return money.currency().equals(to) ? money : current(to).convert(money, to);
    }
}
