package com.idleo.controlplane;

import java.util.Currency;

/**
 * A price an hour, charged by the minute (ADR 0066): a whole number of the currency's minor units an hour, which is how
 * people read and set it. A minute costs a sixtieth of it, which needn't be whole, so minutes are added up in sixtieths of a
 * minor unit ({@link #sixtieths}) and only a charge is rounded. ₹0.60 an hour is a paisa a minute, so every price from
 * before, a whole number of paise a minute, charges what it always did.
 */
public record HourlyPrice(Money perHour) implements Comparable<HourlyPrice> {

    public HourlyPrice {
        if (!perHour.isPositive()) {
            throw new IllegalArgumentException("a price is more than zero");
        }
    }

    public static HourlyPrice of(long minorUnitsPerHour, String currencyCode) {
        return new HourlyPrice(Money.of(minorUnitsPerHour, currencyCode));
    }

    /** A price in whole paise a minute, as the first API has it. */
    public static HourlyPrice ofPaisePerMinute(int paisePerMinute) {
        return new HourlyPrice(Paise.of(Math.multiplyExact((long) paisePerMinute, 60)));
    }

    public Currency currency() {
        return perHour.currency();
    }

    /** What {@code minutes} cost, in sixtieths of a minor unit: exact, to add to others. */
    public long sixtieths(long minutes) {
        return Math.multiplyExact(perHour.minorUnits(), minutes);
    }

    /** What {@code minutes} cost, rounded up to the minor unit: for what must cover them, such as a hold. */
    public Money forMinutes(long minutes) {
        return roundUp(sixtieths(minutes), currency());
    }

    /** {@code sixtieths} of a minor unit as money, rounded up; nothing for less than one. */
    public static Money roundUp(long sixtieths, Currency currency) {
        return Money.of(sixtieths <= 0 ? 0 : Math.ceilDiv(sixtieths, 60), currency);
    }

    /** Whole minor units a minute, rounded up, for the API's first price fields. */
    public int perMinuteRoundedUp() {
        return Math.toIntExact(forMinutes(1).minorUnits());
    }

    @Override
    public int compareTo(HourlyPrice other) {
        return perHour.compareTo(other.perHour);
    }
}
