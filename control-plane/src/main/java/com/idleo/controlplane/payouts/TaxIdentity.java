package com.idleo.controlplane.payouts;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A tax number (ADR 0066): whose country's, which of its numbers, and the number, written as the country writes it. Made only
 * by {@link #of}, so one that exists has the right shape and, where the country publishes one, the right check digit. Shown
 * only by its last four characters.
 */
public record TaxIdentity(String country, String type, String value) {

    /** One of a country's tax numbers: what people there call it, its shape, and an example for the form. */
    public record Kind(String country, String type, String label, String example, Pattern shape) {}

    private static final List<Kind> KINDS = List.of(
            kind("IN", "pan", "PAN", "AAAPL1234C", "[A-Z]{3}[PHCFATBLJ][A-Z][0-9]{4}[A-Z]"),
            kind("IN", "gstin", "GSTIN", "27AAPFU0939F1ZV", "[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]"),
            kind("AT", "vat", "VAT number", "ATU12345678", "ATU[0-9]{8}"),
            kind("BE", "vat", "VAT number", "BE0123456789", "BE[01][0-9]{9}"),
            kind("BG", "vat", "VAT number", "BG0123456789", "BG[0-9]{9,10}"),
            kind("HR", "vat", "VAT number", "HR12345678901", "HR[0-9]{11}"),
            kind("CY", "vat", "VAT number", "CY12345678Z", "CY[0-9]{8}[A-Z]"),
            kind("CZ", "vat", "VAT number", "CZ12345678", "CZ[0-9]{8,10}"),
            kind("DK", "vat", "VAT number", "DK12345678", "DK[0-9]{8}"),
            kind("EE", "vat", "VAT number", "EE123456789", "EE[0-9]{9}"),
            kind("FI", "vat", "VAT number", "FI12345678", "FI[0-9]{8}"),
            kind("FR", "vat", "VAT number", "FRAB123456789", "FR[0-9A-HJ-NP-Z]{2}[0-9]{9}"),
            kind("DE", "vat", "VAT number", "DE123456789", "DE[0-9]{9}"),
            kind("GR", "vat", "VAT number", "EL123456789", "EL[0-9]{9}"),
            kind("HU", "vat", "VAT number", "HU12345678", "HU[0-9]{8}"),
            kind("IE", "vat", "VAT number", "IE1234567AB", "IE[0-9][0-9A-Z+*][0-9]{5}[A-Z]{1,2}"),
            kind("IT", "vat", "VAT number", "IT12345678901", "IT[0-9]{11}"),
            kind("LV", "vat", "VAT number", "LV12345678901", "LV[0-9]{11}"),
            kind("LT", "vat", "VAT number", "LT123456789123", "LT([0-9]{9}|[0-9]{12})"),
            kind("LU", "vat", "VAT number", "LU12345678", "LU[0-9]{8}"),
            kind("MT", "vat", "VAT number", "MT12345678", "MT[0-9]{8}"),
            kind("NL", "vat", "VAT number", "NL123456789B12", "NL[0-9A-Z+*]{10}[0-9]{2}"),
            kind("PL", "vat", "VAT number", "PL1234567890", "PL[0-9]{10}"),
            kind("PT", "vat", "VAT number", "PT123456789", "PT[0-9]{9}"),
            kind("RO", "vat", "VAT number", "RO1234567891", "RO[0-9]{2,10}"),
            kind("SK", "vat", "VAT number", "SK1234567891", "SK[0-9]{10}"),
            kind("SI", "vat", "VAT number", "SI12345678", "SI[0-9]{8}"),
            kind("ES", "vat", "VAT number", "ESA1234567Z", "ES[0-9A-Z][0-9]{7}[0-9A-Z]"),
            kind("SE", "vat", "VAT number", "SE123456789123", "SE[0-9]{12}"),
            kind("GB", "vat", "VAT number", "GB123456789", "GB([0-9]{9}|[0-9]{12})"),
            kind("CH", "vat", "VAT number", "CHE123456789MWST", "CHE[0-9]{9}(MWST|TVA|IVA)"),
            kind("NO", "vat", "VAT number", "123456789MVA", "[0-9]{9}MVA"),
            kind("US", "ein", "EIN", "12-3456789", "[0-9]{2}-[0-9]{7}"),
            kind("CA", "gst", "GST/HST number", "123456789RT0002", "[0-9]{9}RT[0-9]{4}"),
            kind("AU", "abn", "ABN", "51824753556", "[0-9]{11}"),
            kind("NZ", "gst", "GST number", "123456789", "[0-9]{8,9}"),
            kind("SG", "gst", "GST registration number", "M12345678X", "[0-9A-Z]{9,10}"),
            kind("JP", "trn", "Registration number", "T1234567891234", "T[0-9]{13}"));

    private static Kind kind(String country, String type, String label, String example, String shape) {
        return new Kind(country, type, label, example, Pattern.compile(shape));
    }

    /** The country's numbers we take; none where we don't know them yet. */
    public static List<Kind> kinds(String country) {
        return KINDS.stream().filter(kind -> kind.country().equals(country)).toList();
    }

    /** The number as its country writes it, or empty when it isn't one. Spaces and, but for the EIN's, dashes and dots go. */
    public static Optional<TaxIdentity> of(String country, String type, String given) {
        var value = given.strip().toUpperCase(Locale.ROOT).replaceAll("\\s", "");
        if (type.equals("ein")) {
            value = value.matches("[0-9]{9}") ? value.substring(0, 2) + "-" + value.substring(2) : value;
        } else {
            value = value.replaceAll("[.-]", "");
        }
        var written = value;
        return kinds(country).stream()
                .filter(kind -> kind.type().equals(type)
                        && kind.shape().matcher(written).matches())
                .filter(kind -> !type.equals("abn") || abn(written))
                .findFirst()
                .map(kind -> new TaxIdentity(country, type, written));
    }

    /** Australia's check: the digits, the first less one, weighted, divide by 89 (abr.business.gov.au). */
    private static boolean abn(String digits) {
        int[] weights = {10, 1, 3, 5, 7, 9, 11, 13, 15, 17, 19};
        int sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += (digits.charAt(i) - '0' - (i == 0 ? 1 : 0)) * weights[i];
        }
        return sum % 89 == 0;
    }

    public String last4() {
        return value.substring(value.length() - 4);
    }

    /** Never the number itself in a log or an error. */
    @Override
    public String toString() {
        return country + " " + type + " …" + last4();
    }
}
