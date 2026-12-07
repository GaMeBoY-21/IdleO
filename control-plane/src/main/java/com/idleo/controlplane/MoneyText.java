package com.idleo.controlplane;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.Locale;

/**
 * Money as people read it (ADR 0066): every digit its currency has, its symbol, and a true minus sign. In English rupees are
 * grouped the Indian way, ₹1,23,456.78, and everything else in thousands, $1,234.56 and BHD 1.250; another language writes
 * money as that language does. The web app's {@code formatMoney} does the same, and both are checked against the cases in
 * api/money-format.json, so an email and a screen show one figure the same way. Never through floating point.
 */
public final class MoneyText {

    private static final char NO_BREAK_SPACE = ' ';

    private MoneyText() {}

    /** In English, the only language there is so far. */
    public static String format(Money money) {
        return format(money, Locale.ENGLISH);
    }

    public static String format(Money money, AccountProfile reader) {
        return format(money, reader.language());
    }

    public static String format(Money money, Locale language) {
        var currency = money.currency();
        int digits = currency.getDefaultFractionDigits();
        if (!language.getLanguage().equals("en")) {
            var format = NumberFormat.getCurrencyInstance(language);
            format.setCurrency(currency);
            format.setMinimumFractionDigits(digits);
            format.setMaximumFractionDigits(digits);
            return format.format(BigDecimal.valueOf(money.minorUnits(), digits)).replace('-', '−');
        }
        var text = new StringBuilder(Long.toString(money.minorUnits()).replace("-", ""));
        while (text.length() < digits + 1) {
            text.insert(0, '0');
        }
        var whole = text.substring(0, text.length() - digits);
        var fraction = digits == 0 ? "" : "." + text.substring(text.length() - digits);
        return (money.isNegative() ? "−" : "")
                + symbol(currency)
                + grouped(whole, currency.equals(Paise.INR))
                + fraction;
    }

    /** The symbol as American English has it ($, A$, €, ₹), or the code and a space for a currency without one. */
    private static String symbol(Currency currency) {
        var symbol = currency.getSymbol(Locale.US);
        return Character.isLetter(symbol.charAt(symbol.length() - 1)) ? symbol + NO_BREAK_SPACE : symbol;
    }

    /** 1234567 gives 1,234,567; the Indian way, 12,34,567: the last three digits, then pairs. */
    private static String grouped(String whole, boolean indian) {
        var grouped = new StringBuilder(whole);
        int group = 3;
        for (int at = whole.length() - group; at > 0; at -= group) {
            grouped.insert(at, ',');
            group = indian ? 2 : 3;
        }
        return grouped.toString();
    }
}
