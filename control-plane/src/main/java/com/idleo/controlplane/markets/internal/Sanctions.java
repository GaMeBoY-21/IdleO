package com.idleo.controlplane.markets.internal;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** What sanctions rule out (ADR 0066). */
final class Sanctions {

    /**
     * Countries under comprehensive sanctions by the US (OFAC), the UN or the EU: never open, whoever asks. The database
     * refuses them too (markets_never_sanctioned), and a test keeps the two lists equal. LEGAL(confirm)
     */
    static final Set<String> COUNTRIES = Set.of("CU", "IR", "KP", "SY");

    private Sanctions() {}

    /**
     * A name as two are compared: no accents, case or punctuation, its words in order, so "José PÉREZ-García" and "Perez
     * Garcia, Jose" are one. Empty for a name of one word or none: one word matches too many people to mean anything.
     */
    static String key(String name) {
        var plain = Normalizer.normalize(name, Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .strip();
        var words =
                Arrays.stream(plain.split(" ")).filter(word -> !word.isBlank()).toList();
        return words.size() < 2 ? "" : words.stream().sorted().distinct().collect(Collectors.joining(" "));
    }
}
