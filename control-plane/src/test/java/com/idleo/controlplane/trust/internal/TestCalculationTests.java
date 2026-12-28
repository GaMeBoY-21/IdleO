package com.idleo.controlplane.trust.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The calculation a test job is (ADR 0093): what we work out is what PyTorch does, and only the whole work gives its answer. */
class TestCalculationTests {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final TestCalculation SMALL =
            new TestCalculation(-1234567890123456789L, 256, 24, TestCalculation.threshold(256, 24));

    /** trust/main.py's own answer for these numbers, run with PyTorch 2.8.0 on a processor on 2026-12-28. */
    private static final String PYTORCHS_ANSWER = "2372217f4aa7aabdf54003c7ba689bce16f27217f11fd4a8ac9fe59d5c3e9cec";

    @Test
    void weWorkOutTheAnswerPyTorchGives() throws Exception {
        var digest = MessageDigest.getInstance("SHA-256").digest(SMALL.answer().getBytes(StandardCharsets.UTF_8));

        assertThat(HexFormat.of().formatHex(digest)).isEqualTo(PYTORCHS_ANSWER);
    }

    @Test
    void theRightAnswerIsRight() {
        assertThat(SMALL.wrong(SMALL.answer(), RANDOM)).isEmpty();
    }

    @Test
    void anAnswerWithWorkMissingOrMadeUpIsWrong() {
        var lines = SMALL.answer().lines().toList();
        var half = lines.stream().limit(lines.size() / 2).collect(Collectors.joining("\n"));
        var guessed = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            guessed.append(i % 24).append(' ').append(i % 256).append('\n');
        }

        assertThat(SMALL.wrong("", RANDOM)).isPresent();
        assertThat(SMALL.wrong(half, RANDOM)).as("half the work").isPresent();
        assertThat(SMALL.wrong((half + "\n").repeat(2), RANDOM))
                .as("half of it, twice")
                .isPresent();
        assertThat(SMALL.wrong(guessed.toString(), RANDOM)).as("guessed").isPresent();
        assertThat(SMALL.wrong("24 0\n", RANDOM)).as("no such block").isPresent();
        assertThat(SMALL.wrong("one two\n", RANDOM)).as("no numbers").isPresent();
        assertThat(SMALL.wrong("1\n", RANDOM)).as("half a line").isPresent();
    }

    @Test
    void anotherSeedsAnswerIsWrong() {
        var other = new TestCalculation(1, 256, 24, SMALL.threshold());

        assertThat(SMALL.wrong(other.answer(), RANDOM)).isPresent();
    }

    /** A full-sized one: its numbers are in the program, and looking at an answer takes us seconds, not minutes. */
    @Test
    void aFullSizedOneIsCheckedInSeconds() {
        var full = TestCalculation.of(RANDOM, TestJobs.SIZE, 1_000 * TestJobs.WORK.toSeconds());
        var made = new StringBuilder();
        for (int i = 0; i < TestCalculation.EXPECTED; i++) {
            made.append(i % full.blocks()).append(' ').append(i).append('\n');
        }

        assertThat(full.code())
                .contains("SEED = " + full.seed(), "BLOCKS = " + full.blocks(), "THRESHOLD = " + full.threshold())
                .doesNotContainPattern("@[A-Z]+@");
        var started = System.nanoTime();
        assertThat(full.wrong(made.toString(), RANDOM)).isPresent();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(20));
    }
}
