package com.idleo.controlplane;

import java.util.Currency;

/**
 * India's money (ADR 0005, ADR 0066): {@link Money} in INR, whose minor unit is the paisa. For what is INR by its nature:
 * Razorpay and RazorpayX, GST, TDS and India's statutory limits. Anything else takes its currency from the account, the
 * listing or the row it reads.
 */
public final class Paise {

    public static final Currency INR = Currency.getInstance("INR");

    public static final Money ZERO = Money.zero(INR);

    private Paise() {}

    public static Money of(long paise) {
        return new Money(paise, INR);
    }
}
