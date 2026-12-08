package com.idleo.controlplane;

import java.util.Currency;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Amounts offered to choose from, such as a top-up's packs and a job's budgets (ADR 0066): they're set in rupees, and offered
 * in another currency as the round figures nearest them, 1, 2 or 5 and noughts, never as ₹500 turned into $5.79.
 */
public final class RoundAmounts {

    private final Currency currency;
    /** Null when they stay as they're set: in rupees, or with no rate. */
    private final ExchangeRates.@Nullable Quote quote;

    private RoundAmounts(Currency currency, ExchangeRates.@Nullable Quote quote) {
        this.currency = currency;
        this.quote = quote;
    }

    /** Amounts offered in {@code currency}: the rates are asked for once, however many there are, and never for rupees. */
    public static RoundAmounts in(Currency currency, ExchangeRates rates) {
        if (currency.equals(Paise.INR)) {
            return new RoundAmounts(currency, null);
        }
        var quote = rates.current(currency);
        return new RoundAmounts(currency, quote.covers(Paise.INR) ? quote : null);
    }

    /** {@code paise} in the currency, round; rupees stay as they're set, and so does everything with no rate. */
    public long of(long paise) {
        return quote == null
                ? paise
                : round(quote.convert(Paise.of(paise), currency).minorUnits());
    }

    /** The same of each, with two that round alike offered once. */
    public List<Long> of(List<Long> paise) {
        return paise.stream().map(this::of).distinct().toList();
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
