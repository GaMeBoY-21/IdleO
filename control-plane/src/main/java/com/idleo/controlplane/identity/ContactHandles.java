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

    /**
     * A text ready to match: lower case, and for phone numbers without its dates and times. {@code at} says where each of
     * its characters was in what was typed, so what's found can be pointed at.
     */
    private static final class Prepared {
        final String value;
        final int[] at;

        private Prepared(String value, int[] at) {
            this.value = value;
            this.at = at;
        }

        static Prepared lower(String text) {
            var lower = new StringBuilder(text.length());
            var at = new int[text.length() * 3];
            for (var i = 0; i < text.length(); ) {
                var end = i + Character.charCount(text.codePointAt(i));
                var piece = text.substring(i, end).toLowerCase(Locale.ROOT);
                for (var c = 0; c < piece.length(); c++) {
                    at[lower.length()] = i + Math.min(c, end - i - 1);
                    lower.append(piece.charAt(c));
                }
                i = end;
            }
            return new Prepared(lower.toString(), at);
        }

        /** Each date and time as one space, as a person reading past it would. */
        Prepared withoutDatesAndTimes() {
            var found = DATES_AND_TIMES.matcher(value);
            var kept = new StringBuilder(value.length());
            var moved = new int[value.length()];
            var from = 0;
            while (found.find()) {
                for (var i = from; i < found.start(); i++) {
                    moved[kept.length()] = at[i];
                    kept.append(value.charAt(i));
                }
                moved[kept.length()] = at[found.start()];
                kept.append(' ');
                from = found.end();
            }
            for (var i = from; i < value.length(); i++) {
                moved[kept.length()] = at[i];
                kept.append(value.charAt(i));
            }
            return new Prepared(kept.toString(), moved);
        }
    }

    /**
     * What was found and where: {@code text.substring(start, end)} is the part to take out.
     */
    public record Found(Kind kind, int start, int end) {}

    private ContactHandles() {}

    /** The first thing found in {@code text} that may not be passed on IdleO, if any. */
    public static Optional<Kind> find(@Nullable String text) {
        return locate(text).map(Found::kind);
    }

    /** As {@link #find}, with where in {@code text} it is. */
    public static Optional<Found> locate(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        var lower = Prepared.lower(text);
        var digits = lower.withoutDatesAndTimes();
        for (var rule : RULES) {
            var in = rule.kind() == Kind.PHONE ? digits : lower;
            var match = rule.pattern().matcher(in.value);
            if (match.find()) {
                return Optional.of(new Found(rule.kind(), in.at[match.start()], in.at[match.end() - 1] + 1));
            }
        }
        return Optional.empty();
    }

    /**
     * A phone number that {@code text} completes among one person's other words to the same reader: "98765" and then
     * "43210". The phone rules only, and only a number that reaches into {@code text}; the result points into {@code
     * text}.
     *
     * @param before what they wrote earlier, oldest first
     * @param after what they wrote later, for words being edited
     */
    public static Optional<Found> phoneAcross(String before, String text, String after) {
        var offset = before.length() + 1;
        var digits = Prepared.lower(before + " " + text + " " + after).withoutDatesAndTimes();
        for (var rule : RULES) {
            if (rule.kind() != Kind.PHONE) {
                continue;
            }
            var match = rule.pattern().matcher(digits.value);
            while (match.find()) {
                var from = Math.max(0, digits.at[match.start()] - offset);
                var to = Math.min(text.length(), digits.at[match.end() - 1] + 1 - offset);
                // Separators alone ("nine eight ... ,") aren't a part of the number.
                if (from < to && text.substring(from, to).codePoints().anyMatch(Character::isLetterOrDigit)) {
                    return Optional.of(new Found(Kind.PHONE, from, to));
                }
            }
        }
        return Optional.empty();
    }

    /** Whether {@code text} holds anything {@link #find} finds. */
    public static boolean found(@Nullable String text) {
        return find(text).isPresent();
    }
}
