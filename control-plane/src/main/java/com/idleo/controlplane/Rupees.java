package com.idleo.controlplane;

/** Integer paise as people read them, ₹1,23,456.78: {@link MoneyText} for what is INR by its nature ({@link Paise}). */
public final class Rupees {

    private Rupees() {}

    public static String format(long paise) {
        return MoneyText.format(Paise.of(paise));
    }
}
