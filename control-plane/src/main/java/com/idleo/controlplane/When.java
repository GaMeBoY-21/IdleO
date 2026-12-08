package com.idleo.controlplane;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A moment inside a message (ADR 0066). Whoever writes the message doesn't know where its reader is, so it carries the moment
 * itself, between two characters no text has, and it's written in the reader's own time zone and language as the message is
 * sent: {@code "deleted from " + When.day(at)}, then {@link #said}.
 */
public final class When {

    private static final char OPEN = '';
    private static final char CLOSE = '';
    private static final Pattern MOMENT = Pattern.compile(OPEN + "([A-Z_]+):(-?\\d+)" + CLOSE);

    /** How much of it is written, in English; another language writes the same parts its own way. */
    private enum Style {
        DAY("d MMMM", "MMMMd"),
        SHORT_DAY("d MMM", "MMMd"),
        DATE("d MMM yyyy", "yMMMd"),
        LONG_DATE("d MMMM yyyy", "yMMMMd"),
        TIME("d MMMM, h:mm a", "MMMMdjmm");

        private final String english;
        private final String parts;

        Style(String english, String parts) {
            this.english = english;
            this.parts = parts;
        }

        DateTimeFormatter in(Locale language) {
            return language.getLanguage().equals("en")
                    ? DateTimeFormatter.ofPattern(english, Locale.ENGLISH)
                    : DateTimeFormatter.ofLocalizedPattern(parts).withLocale(language);
        }
    }

    private When() {}

    /** "12 November". */
    public static String day(Instant at) {
        return mark(Style.DAY, at);
    }

    /** "12 Nov". */
    public static String shortDay(Instant at) {
        return mark(Style.SHORT_DAY, at);
    }

    /** "12 Nov 2026". */
    public static String date(Instant at) {
        return mark(Style.DATE, at);
    }

    /** "12 November 2026". */
    public static String longDate(Instant at) {
        return mark(Style.LONG_DATE, at);
    }

    /** "12 November, 4:05 PM". */
    public static String time(Instant at) {
        return mark(Style.TIME, at);
    }

    private static String mark(Style style, Instant at) {
        return OPEN + style.name() + ":" + at.getEpochSecond() + CLOSE;
    }

    /** The text with each moment written for its reader. */
    public static String said(String text, AccountProfile reader) {
        if (text.indexOf(OPEN) < 0) {
            return text;
        }
        return MOMENT.matcher(text)
                .replaceAll(found -> Matcher.quoteReplacement(Style.valueOf(found.group(1))
                        .in(reader.language())
                        .format(Instant.ofEpochSecond(Long.parseLong(found.group(2)))
                                .atZone(reader.zone()))));
    }
}
