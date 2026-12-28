package com.idleo.controlplane.trust.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;

/**
 * A calculation that takes a GPU a minute or so and us about a second to check (ADR 0093): {@code trust/main.py}, run by a laptop
 * as a renter's own program would be, and this, which looks at its answer.
 *
 * <p>From a random seed come one fixed matrix and {@code blocks} others, each {@code size} square with whole numbers under
 * {@value #MODULUS}. Each is multiplied by the fixed one, which 32-bit floats do exactly, on any GPU and in any order, since no
 * sum reaches 2<sup>24</sup>. A row of a product is kept when a hash of the whole row falls under {@code threshold}, which about
 * {@value #EXPECTED} rows do. The answer is where those rows are.
 *
 * <p><b>Why nobody gets there without the work:</b> the hash isn't linear, so the known short cuts for a sum of a product's
 * columns don't give it: every number of the row is needed. The rows that will be kept can't be guessed, so an answer with
 * nearly all of them took nearly all of the multiplications. <b>Why it's cheap to check:</b> one row costs {@code size}² steps, where a block
 * costs {@code size}³, and a row that isn't right gives a whole answer away, so {@value #LOOKED_AT} drawn at random after the answer is
 * in are enough.
 *
 * <p>It doesn't say <i>what</i> did the work: a processor or another machine fast enough gives the same answer.
 */
record TestCalculation(long seed, int size, int blocks, long threshold) {

    static final int MODULUS = 61;
    /** How many rows are kept on average. */
    static final int EXPECTED = 1024;
    /** How many of the rows an answer names are worked out again. */
    static final int LOOKED_AT = 64;
    /** Fewer than this is an answer with work missing: five standard deviations under the average, one honest answer in millions. */
    static final int LEAST = EXPECTED - 5 * 32;

    private static final long STEP = 0x9E3779B97F4A7C15L;
    private static final long STREAM = 0xD1B54A32D192ED03L;
    private static final long FIRST = 0xBF58476D1CE4E5B9L;
    private static final long SECOND = 0x94D049BB133111EBL;

    private static final String PROGRAM = program();

    TestCalculation {
        if ((long) (MODULUS - 1) * (MODULUS - 1) * size >= 1 << 24) {
            throw new IllegalArgumentException("a sum of " + size + " products isn't exact in 32-bit floats");
        }
    }

    /** One of {@code billions} billion calculations (a multiplication and an addition are two), from a new random seed. */
    static TestCalculation of(SecureRandom random, int size, double billions) {
        double each = 2.0 * size * size * size / 1e9;
        int blocks = Math.max(1, (int) Math.ceil(billions / each));
        return new TestCalculation(random.nextLong(), size, blocks, threshold(size, blocks));
    }

    static long threshold(int size, int blocks) {
        return (long) (0x1p63 * Math.min(1, EXPECTED / ((double) size * blocks)));
    }

    private static String program() {
        try {
            return new ClassPathResource("trust/main.py").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("trust/main.py isn't in the jar", e);
        }
    }

    /** The program that does it, with this calculation's numbers. */
    String code() {
        return PROGRAM.replace("@SEED@", Long.toString(seed))
                .replace("@SIZE@", Integer.toString(size))
                .replace("@BLOCKS@", Integer.toString(blocks))
                .replace("@THRESHOLD@", Long.toString(threshold));
    }

    /** What's wrong with an answer, or empty when it's right. {@code random} draws the rows looked at. */
    Optional<String> wrong(String answer, SecureRandom random) {
        record Row(int block, int row) {}
        var rows = new LinkedHashSet<Row>();
        for (var line : answer.lines().limit(4L * EXPECTED).toList()) {
            var parts = line.strip().split(" ");
            try {
                var row = new Row(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
                if (parts.length != 2
                        || row.block() < 0
                        || row.block() >= blocks
                        || row.row() < 0
                        || row.row() >= size) {
                    return Optional.of("a line of its answer isn't a row of the calculation");
                }
                rows.add(row);
            } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
                return Optional.of("a line of its answer isn't a row of the calculation");
            }
        }
        if (rows.size() < LEAST) {
            return Optional.of("it named " + rows.size() + " rows, where about " + EXPECTED + " are right and " + LEAST
                    + " is the least");
        }
        List<Row> looked = new ArrayList<>(rows);
        Collections.shuffle(looked, random);
        looked = looked.subList(0, Math.min(LOOKED_AT, looked.size()));
        var fixed = fixed();
        long bad = looked.stream()
                .filter(row -> !kept(fixed, row.block(), row.row()))
                .count();
        return bad == 0
                ? Optional.empty()
                : Optional.of(bad + " of " + looked.size() + " rows it named, worked out again, aren't right");
    }

    private byte[] fixed() {
        var fixed = new byte[size * size];
        for (int i = 0; i < fixed.length; i++) {
            fixed[i] = value(0, i);
        }
        return fixed;
    }

    /** Whether row {@code row} of block {@code block}'s product is one to keep. */
    private boolean kept(byte[] fixed, int block, int row) {
        var sums = new int[size];
        for (int k = 0; k < size; k++) {
            int factor = value(block + 1L, (long) row * size + k);
            int from = k * size;
            for (int column = 0; column < size; column++) {
                sums[column] += factor * fixed[from + column];
            }
        }
        long hash = 0;
        for (int column = 0; column < size; column++) {
            long x = (sums[column] + ((long) column << 24)) * FIRST;
            hash += (x ^ (x >>> 32)) * SECOND;
        }
        return mixed(hash) >>> 1 < threshold;
    }

    private byte value(long matrix, long index) {
        return (byte) ((mixed(seed + matrix * STREAM + index * STEP) >>> 33) % MODULUS);
    }

    private static long mixed(long value) {
        long x = (value ^ (value >>> 30)) * FIRST;
        x = (x ^ (x >>> 27)) * SECOND;
        return x ^ (x >>> 31);
    }

    /** Every row to keep, worked out here: only for a calculation small enough, in a test. */
    String answer() {
        var fixed = fixed();
        var answer = new StringBuilder();
        for (int block = 0; block < blocks; block++) {
            for (int row = 0; row < size; row++) {
                if (kept(fixed, block, row)) {
                    answer.append(block).append(' ').append(row).append('\n');
                }
            }
        }
        return answer.toString();
    }
}
