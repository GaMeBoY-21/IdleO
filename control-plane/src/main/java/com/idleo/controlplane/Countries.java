package com.idleo.controlplane;

import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/** The world's countries (ADR 0066): ISO 3166-1 alpha-2 codes, as the JDK has them. */
public final class Countries {

    /** Every country and territory with a code. */
    public static final Set<String> ALL = Set.copyOf(Locale.getISOCountries(Locale.IsoCountryCode.PART1_ALPHA2));

    /** The European Union's 27 members: where a renter's data stays under "only hosts in the EU". */
    public static final Set<String> EU = Set.of(
            "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU", "IE", "IT", "LV", "LT", "LU",
            "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE");

    private Countries() {}

    /** The country's name for a reader, "Germany". */
    public static String name(String code, Locale language) {
        return Locale.of("", code).getDisplayCountry(language);
    }

    /** Every code in order, for a list that's the same each time. */
    public static Set<String> inOrder() {
        return new TreeSet<>(ALL);
    }
}
