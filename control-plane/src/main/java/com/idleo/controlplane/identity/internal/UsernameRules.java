package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.identity.ContactHandles;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.ClassPathResource;

/**
 * What a username may be (ADR 0077), with nothing read or written: its form, the reserved and obscene words of {@code
 * identity/reserved-usernames.txt}, and no contact details ({@link ContactHandles}). Whether it's free is the database's
 * to say ({@link UsernameStore}).
 */
final class UsernameRules {

    static final int SHORTEST = 3;
    static final int LONGEST = 20;

    /** Lowercase ASCII letters and digits, with single '.' or '_' between them, starting with a letter. */
    private static final Pattern FORM = Pattern.compile("[a-z][a-z0-9]*(?:[._][a-z0-9]+)*");

    private static final Pattern ASCII_PRINTABLE = Pattern.compile("[\\x21-\\x7e]+");

    /** Why a name can't be had; {@code detail} is what the person reads. */
    enum Verdict {
        ALLOWED(null),
        TOO_SHORT("Use at least 3 characters."),
        TOO_LONG("Use at most 20 characters."),
        NOT_ASCII("Use only the letters a to z, digits, '.' and '_'."),
        BAD_START("Start with a letter."),
        BAD_CHARACTERS("Use only the letters a to z, digits, '.' and '_'."),
        BAD_SEPARATORS("Put '.' and '_' only between letters or digits, one at a time."),
        CONTACT_DETAILS("A username can't hold a phone number, an email address, or a way to pay or message."),
        RESERVED("That name is kept for IdleO.");

        private final @Nullable String detail;

        Verdict(@Nullable String detail) {
            this.detail = detail;
        }

        @Nullable
        String detail() {
            return detail;
        }

        boolean allowed() {
            return this == ALLOWED;
        }
    }

    private record Words(
            Set<String> contains, Set<String> edges, Set<String> is, Set<String> routes, Set<String> obscene) {}

    private static final Words WORDS = load();

    private UsernameRules() {}

    /** The name as it's stored and shown: without the spaces around it, lowercase. Other alphabets stay as typed. */
    static String normalise(String typed) {
        var stripped = typed.strip();
        // Lowercase only ASCII: Java would turn the Kelvin sign into a plain 'k', letting a look-alike through.
        var out = new StringBuilder(stripped.length());
        for (var c : stripped.toCharArray()) {
            out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
        }
        return out.toString();
    }

    /** Whether {@code typed} may be someone's username, and if not, why. */
    static Verdict judge(String typed) {
        var name = normalise(typed);
        if (name.length() < SHORTEST) {
            return Verdict.TOO_SHORT;
        }
        if (name.length() > LONGEST) {
            return Verdict.TOO_LONG;
        }
        if (!ASCII_PRINTABLE.matcher(name).matches()) {
            return Verdict.NOT_ASCII;
        }
        if (name.charAt(0) < 'a' || name.charAt(0) > 'z') {
            return Verdict.BAD_START;
        }
        if (!name.chars().allMatch(c -> (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_')) {
            return Verdict.BAD_CHARACTERS;
        }
        if (!FORM.matcher(name).matches()) {
            return Verdict.BAD_SEPARATORS;
        }
        if (ContactHandles.found(name) || name.replaceAll("[^0-9]", "").length() >= 8) {
            return Verdict.CONTACT_DETAILS;
        }
        if (reserved(name)) {
            return Verdict.RESERVED;
        }
        return Verdict.ALLOWED;
    }

    /** Whether a name of the right form is one of ours, a route's word or obscene. */
    static boolean reserved(String name) {
        var parts = new ArrayList<String>();
        for (var part : name.split("[._]")) {
            parts.addAll(readings(part));
        }
        var words = readings(name.replace(".", "").replace("_", ""));
        for (var word : words) {
            if (WORDS.routes().contains(word)
                    || WORDS.is().contains(word)
                    || WORDS.edges().contains(word)
                    || WORDS.obscene().contains(word)) {
                return true;
            }
            for (var held : WORDS.contains()) {
                if (word.contains(held)) {
                    return true;
                }
            }
            for (var held : WORDS.edges()) {
                if (word.startsWith(held) || word.endsWith(held)) {
                    return true;
                }
            }
            for (var held : WORDS.obscene()) {
                if (held.length() >= 5 && word.contains(held)) {
                    return true;
                }
            }
        }
        for (var part : parts) {
            if (WORDS.is().contains(part)
                    || WORDS.edges().contains(part)
                    || WORDS.obscene().contains(part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The ways a piece of a name reads as a word: its digits at the end dropped, then its digits read as the letters they
     * stand for, with 1 both as i and as l.
     */
    static List<String> readings(String piece) {
        var trimmed = piece.replaceAll("[0-9]+$", "");
        if (trimmed.isEmpty()) {
            return List.of(piece);
        }
        var asI = letters(trimmed.replace('1', 'i'));
        var asL = letters(trimmed.replace('1', 'l'));
        return asI.equals(asL) ? List.of(asI) : List.of(asI, asL);
    }

    private static String letters(String piece) {
        return piece.replace('0', 'o')
                .replace('3', 'e')
                .replace('4', 'a')
                .replace('5', 's')
                .replace('7', 't')
                .replace('8', 'b');
    }

    private static Words load() {
        var contains = new HashSet<String>();
        var edges = new HashSet<String>();
        var is = new HashSet<String>();
        var routes = new HashSet<String>();
        var obscene = new HashSet<String>();
        String text;
        try (var in = new ClassPathResource("identity/reserved-usernames.txt").getInputStream()) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException missing) {
            throw new UncheckedIOException("identity/reserved-usernames.txt can't be read", missing);
        }
        for (var line : text.lines().toList()) {
            var stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            var colon = stripped.indexOf(':');
            if (colon < 0) {
                throw new IllegalStateException("reserved-usernames.txt: a line without its rule: " + stripped);
            }
            var into = switch (stripped.substring(0, colon)) {
                case "contains" -> contains;
                case "edges" -> edges;
                case "is" -> is;
                case "route" -> routes;
                case "obscene" -> obscene;
                default -> throw new IllegalStateException("reserved-usernames.txt: an unknown rule: " + stripped);
            };
            for (var word : stripped.substring(colon + 1).strip().split("\\s+")) {
                into.add(word.toLowerCase(Locale.ROOT));
            }
        }
        return new Words(
                Set.copyOf(contains), Set.copyOf(edges), Set.copyOf(is), Set.copyOf(routes), Set.copyOf(obscene));
    }
}
