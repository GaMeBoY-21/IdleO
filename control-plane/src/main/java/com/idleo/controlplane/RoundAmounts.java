package com.idleo.controlplane;

import java.util.Currency;
import java.util.List;

/**
 * Amounts offered to choose from, such as a top-up's packs and a job's budgets (ADR 0066): they're set in rupees, and offered
 * in another currency as the round figures nearest them, 1, 2 or 5 and noughts, never as ₹500 turned into $5.79.
 */
public final class RoundAmounts {

    private RoundAmounts() {}

    /** {@code paise} in {@code currency}, round; rupees stay as they're set, and so does everything with no rate. */
    public static Money of(long paise, Currency currency, ExchangeRates rates) {
        var rupees = Paise.of(paise);
        var quote = rates.current(currency);
        return currency.equals(Paise.INR) || !quote.covers(Paise.INR)
                ? rupees.withMinorUnits(paise)
                : Money.of(round(quote.convert(rupees, currency).minorUnits()), currency);
    }

    /** The same of each, with two that round alike offered once. */
    public static List<Long> of(List<Long> paise, Currency currency, ExchangeRates rates) {
        return paise.stream()
                .map(amount -> of(amount, currency, rates).minorUnits())
                .distinct()
                .toList();
    }

    /** The nearest of 1, 2, 5, 10, 20, 50, …, by how many times it's off rather than by how much. */
    static long round(long exact) {
        long best = 1;
        double least = Double.MAX_VALUE;
        for (long ten = 1; ten <= exact * 10L && ten > 0; ten *= 10) {
            for (long step : new long[] {1, 2, 5}) {
                double off = Math.abs(Math.log((double) (step * ten) / Math.max(1, exact)));
                if (off < least) {
                    least = off;
                    best = step * ten;
                }
            }
        }
        return best;
    }
}
