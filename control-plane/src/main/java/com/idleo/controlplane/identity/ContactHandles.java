package com.idleo.controlplane.identity;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The one rule for what people may not pass each other on IdleO (ADR 0077, ADR 0073): a phone number, an email address, a
 * UPI ID, another way to be paid, or a way to talk in another app. Renters and hosts meet only as {@code @username}, so
 * nobody learns who the other is and no deal moves off the platform. A message holding one is held back for the sender
 * to edit; a username holding one is refused. A few false positives are the price of a rule that's simple to read.
 *
 * <p>Words are matched between letters only, never inside one: {@code upi} is found in "my upi" and "pay_upi", not in
 * "cupid". Usernames use {@code .} and {@code _} between words, so they count as gaps too.
 */
public final class ContactHandles {

    /** What was found, for tests and counts; a person is told the same sentence whatever it was. */
    public enum Kind {
        PHONE,
        EMAIL,
        UPI,
        PAYMENT,
        MESSAGING_APP
    }

    private record Rule(Kind kind, Pattern pattern) {}

    /** Not inside a word: no letter or digit right before or after. */
    private static String word(String alternatives) {
        return "(?<![a-z0-9])(?:" + alternatives + ")(?![a-z0-9])";
    }

    /** Not inside a word, but may run on into digits or a name: "paytm9876", "gpayravi". */
    private static String start(String alternatives) {
        return "(?<![a-z])(?:" + alternatives + ")";
    }

    private static final String TLD = "(?:com|in|net|org|co|io|me|ai)";

    private static final List<Rule> RULES = List.of(
            // Ten or more digits, with spaces, dots, dashes, underscores, slashes or brackets between them, and an
            // optional
            // +: every Indian mobile (98765 43210, +91-98765-43210) and a landline with its code. Dates and times are
            // taken
            // out first ({@link #withoutDatesAndTimes}), so "2026-12-14 10:30" isn't one, and digits inside a word (a
            // hash,
            // a digest) aren't either.
            new Rule(Kind.PHONE, Pattern.compile("(?<![a-z0-9])\\+?\\d(?:[\\s._()/\\-]{0,3}\\d){9,}(?![a-z])")),
            // Digits spelled out, ten or more in a row: "nine eight seven six ...".
            new Rule(
                    Kind.PHONE,
                    Pattern.compile("(?:(?:zero|one|two|three|four|five|six|seven|eight|nine|oh)[\\s,.\\-]*){10,}")),
            new Rule(Kind.EMAIL, Pattern.compile("[a-z0-9._%+\\-]+@[a-z0-9\\-]+(?:\\.[a-z0-9\\-]+)*\\.[a-z]{2,}")),
            // Written around a filter: "ravi [at] gmail [dot] com", "ravi at gmail dot com".
            new Rule(
                    Kind.EMAIL,
                    Pattern.compile("[a-z0-9._\\-]+\\s*(?:\\[at]|\\(at\\)|\\{at})\\s*[a-z0-9\\-]+\\s*"
                            + "(?:\\.|\\[dot]|\\(dot\\)|\\{dot}|\\sdot\\s)\\s*" + TLD + "(?![a-z])"
                            + "|[a-z0-9._\\-]+\\sat\\s[a-z0-9\\-]+\\s(?:dot|\\[dot]|\\(dot\\))\\s" + TLD
                            + "(?![a-z])")),
            // A mail provider's address, even without the @: "ravi.gmail.com", "ravi_gmail".
            new Rule(
                    Kind.EMAIL,
                    Pattern.compile(start("gmail|yahoo|hotmail|outlook\\.com|rediffmail|protonmail|icloud"))),
            // A UPI ID: a handle at a bank's or an app's name, with no dot after it (an email has one). An image's
            // digest
            // (name@sha256:...) isn't one.
            new Rule(Kind.UPI, Pattern.compile("[a-z0-9._\\-]{2,}@(?!sha\\d)[a-z]{2,}(?![a-z0-9]*\\.[a-z])")),
            new Rule(Kind.UPI, Pattern.compile(word("upi|upi id|vpa|bhim") + "|upi://")),
            new Rule(
                    Kind.PAYMENT,
                    Pattern.compile(start("paytm|phonepe|gpay|googlepay|paypal|mobikwik|freecharge|cashfree|venmo"
                                    + "|cashapp|zelle|bitcoin|usdt|binance|metamask|amazonpay")
                            + "|"
                            + word("phone pe|g pay|google pay|amazon pay|cash app|western union|moneygram"
                                    + "|razorpay\\.me|rzp\\.io|wise\\.com|crypto wallet|btc wallet|ifsc|neft|imps|rtgs"
                                    + "|bank account|account number|a/c no|acc no")
                            // An IFSC code: four letters, a zero, six letters or digits.
                            + "|(?<![a-z0-9])[a-z]{4}0[a-z0-9]{6}(?![a-z0-9])"
                            // A crypto wallet's address.
                            + "|0x[0-9a-f]{40}")),
            new Rule(
                    Kind.MESSAGING_APP,
                    Pattern.compile(start("whatsapp|watsapp|whatsap|telegram|snapchat|facebook|skype|wechat")
                            + "|"
                            + word("whats app|insta|instagram|discord|messenger|viber|kik|signal app"
                                    + "|wa\\.me|t\\.me|fb\\.com|fb\\.me|m\\.me|discord\\.gg|signal\\.me|line\\.me"))));

    /** A date (2026-12-14, 14/12/2026) or a time (10:30, 10:30:15), which hold digits but reach no one. */
    private static final Pattern DATES_AND_TIMES =
            Pattern.compile("\\d{4}-\\d{1,2}-\\d{1,2}|\\d{1,2}/\\d{1,2}/\\d{2,4}|\\d{1,2}:\\d{2}(?::\\d{2})?");

    private static String withoutDatesAndTimes(String text) {
        return DATES_AND_TIMES.matcher(text).replaceAll(" ");
    }

    private ContactHandles() {}

    /** The first thing found in {@code text} that may not be passed on IdleO, if any. */
    public static Optional<Kind> find(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        var lower = text.toLowerCase(Locale.ROOT);
        var digits = withoutDatesAndTimes(lower);
        for (var rule : RULES) {
            if (rule.pattern()
                    .matcher(rule.kind() == Kind.PHONE ? digits : lower)
                    .find()) {
                return Optional.of(rule.kind());
            }
        }
        return Optional.empty();
    }

    /** Whether {@code text} holds anything {@link #find} finds. */
    public static boolean found(@Nullable String text) {
        return find(text).isPresent();
    }
}
