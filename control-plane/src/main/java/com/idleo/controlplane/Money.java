package com.idleo.controlplane;

import java.util.Currency;
import java.util.Objects;

/**
 * An amount of money: a whole number of a currency's minor units (ADR 0005, ADR 0066), paise for INR, cents for USD, yen
 * for JPY, fils for BHD. The exponent is ISO 4217's, as {@link Currency} has it. Never floating point, no arithmetic that
 * silently overflows ({@link ArithmeticException}), and none that mixes currencies ({@link MixedCurrencies}): only a quoted
 * conversion turns one into another. {@link Paise} makes INR's amounts.
 */
public record Money(long minorUnits, Currency currency) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(currency, "money needs its currency");
        if (currency.getDefaultFractionDigits() < 0) {
            throw new IllegalArgumentException(currency.getCurrencyCode() + " has no minor unit, so it can't be money");
        }
    }

    /** Two currencies met in one sum: always a bug, never a rounding. */
    public static final class MixedCurrencies extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        MixedCurrencies(Currency one, Currency other) {
            super("can't mix " + one.getCurrencyCode() + " and " + other.getCurrencyCode() + " without a conversion");
        }
    }

    public static Money of(long minorUnits, Currency currency) {
        return new Money(minorUnits, currency);
    }

    /** The same from the currency's ISO 4217 code, as a database row or a request has it. */
    public static Money of(long minorUnits, String currencyCode) {
        return new Money(minorUnits, Currency.getInstance(currencyCode));
    }

    public static Money zero(Currency currency) {
        return new Money(0, currency);
    }

    /** Nothing, in this amount's currency. */
    public Money none() {
        return new Money(0, currency);
    }

    /** Another amount of this one's currency. */
    public Money withMinorUnits(long other) {
        return new Money(other, currency);
    }

    public String currencyCode() {
        return currency.getCurrencyCode();
    }

    public Money plus(Money other) {
        return new Money(Math.addExact(minorUnits, same(other).minorUnits), currency);
    }

    public Money minus(Money other) {
        return new Money(Math.subtractExact(minorUnits, same(other).minorUnits), currency);
    }

    public Money times(long factor) {
        return new Money(Math.multiplyExact(minorUnits, factor), currency);
    }

    public Money negate() {
        return new Money(Math.negateExact(minorUnits), currency);
    }

    /** The smaller of the two. */
    public Money min(Money other) {
        return isGreaterThan(other) ? other : this;
    }

    /** This amount, or nothing if it's below zero. */
    public Money orNone() {
        return isNegative() ? none() : this;
    }

    public boolean isZero() {
        return minorUnits == 0;
    }

    public boolean isPositive() {
        return minorUnits > 0;
    }

    public boolean isNegative() {
        return minorUnits < 0;
    }

    public boolean isGreaterThan(Money other) {
        return minorUnits > same(other).minorUnits;
    }

    @Override
    public int compareTo(Money other) {
        return Long.compare(minorUnits, same(other).minorUnits);
    }

    private Money same(Money other) {
        if (!currency.equals(other.currency)) {
            throw new MixedCurrencies(currency, other.currency);
        }
        return other;
    }

    /** For logs and errors: "1250 INR minor units". People read {@link MoneyText}. */
    @Override
    public String toString() {
        return minorUnits + " " + currencyCode() + " minor units";
    }
}
