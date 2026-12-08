package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The translation layer (ADR 0066), with a few sentences of German standing in for a language file. */
class WordsTests {

    private static final Words WORDS = new Words(Map.of(
            "de",
            Map.of(
                    "Top-up out of limits", "Aufladung ausserhalb der Grenzen",
                    "The smallest top-up is {0}.", "Die kleinste Aufladung ist {0}.",
                    "{0} can't run on IdleO any more. {1} Nothing was charged.",
                            "{0} kann auf IdleO nicht mehr laufen. {1} Nichts wurde berechnet.",
                    "We've blocked it.", "Wir haben es gesperrt.",
                    "must be from 1 to {0}.", "muss zwischen 1 und {0} liegen.",
                    "Not translated yet.", "")));

    @Test
    void aSentenceKeepsWhatChangesAndAPartThatIsOursIsTranslatedToo() {
        assertThat(WORDS.in(Locale.GERMANY, "The smallest top-up is €5.00."))
                .isEqualTo("Die kleinste Aufladung ist €5.00.");
        assertThat(WORDS.in(
                        Locale.GERMAN, "me/app:1 can't run on IdleO any more. We've blocked it. Nothing was charged."))
                .isEqualTo("me/app:1 kann auf IdleO nicht mehr laufen. Wir haben es gesperrt. Nichts wurde berechnet.");
        assertThat(WORDS.in(Locale.GERMAN, "Not translated yet.")).isEqualTo("Not translated yet.");
        assertThat(WORDS.in(Locale.FRENCH, "We've blocked it.")).isEqualTo("We've blocked it.");
    }

    @Test
    void anErrorIsInTheCallersLanguageAndItsTypeNeverChanges() {
        var problem = org.springframework.http.ProblemDetail.forStatus(400);
        problem.setType(Problem.TOP_UP_OUT_OF_LIMITS.type());
        problem.setTitle("Top-up out of limits");
        problem.setDetail("The smallest top-up is $5.00.");
        problem.setProperty("errors", List.of(new ApiProblem.FieldError("limit", "must be from 1 to 50.")));
        new ProblemWords(WORDS).translate(problem, Locale.GERMAN);
        assertThat(problem.getTitle()).isEqualTo("Aufladung ausserhalb der Grenzen");
        assertThat(problem.getDetail()).isEqualTo("Die kleinste Aufladung ist $5.00.");
        assertThat(problem.getProperties().get("errors"))
                .isEqualTo(List.of(new ApiProblem.FieldError("limit", "muss zwischen 1 und 50 liegen.")));
        assertThat(problem.getType()).isEqualTo(Problem.TOP_UP_OUT_OF_LIMITS.type());
    }

    @Test
    void aMomentIsWrittenWhereItsReaderIs() {
        var text = "Deleted on " + When.day(Instant.parse("2026-12-07T20:00:00Z")) + ".";
        assertThat(When.said(text, AccountProfile.INDIA)).isEqualTo("Deleted on 8 December.");
        assertThat(When.said(
                        text,
                        new AccountProfile(
                                "US", AccountProfile.INDIA.currency(), Locale.ENGLISH, ZoneId.of("America/New_York"))))
                .isEqualTo("Deleted on 7 December.");
        assertThat(When.said(
                        text,
                        new AccountProfile(
                                "DE", AccountProfile.INDIA.currency(), Locale.GERMAN, ZoneId.of("Europe/Berlin"))))
                .isEqualTo("Deleted on 7. Dezember.");
    }
}
