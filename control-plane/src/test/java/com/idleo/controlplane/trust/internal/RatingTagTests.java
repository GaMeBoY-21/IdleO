package com.idleo.controlplane.trust.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** The quick tags: four good ones for 4 and 5 stars, four problems for 1 to 3, each with one name. */
class RatingTagTests {

    @Test
    void fourGoodTagsAndFourProblems() {
        assertThat(Arrays.stream(RatingTag.values()).filter(tag -> tag.kind() == RatingTag.Kind.GOOD))
                .containsExactly(RatingTag.FAST, RatingTag.STABLE, RatingTag.STARTED_QUICKLY, RatingTag.AS_DESCRIBED);
        assertThat(Arrays.stream(RatingTag.values()).filter(tag -> tag.kind() == RatingTag.Kind.PROBLEM))
                .containsExactly(
                        RatingTag.SLOW, RatingTag.DISCONNECTED, RatingTag.SLOW_TO_START, RatingTag.NOT_AS_DESCRIBED);
    }

    @Test
    void goodTagsGoWithFourAndFiveStarsAndProblemsWithOneToThree() {
        for (int stars = 1; stars <= 5; stars++) {
            var kind = stars >= 4 ? RatingTag.Kind.GOOD : RatingTag.Kind.PROBLEM;
            assertThat(RatingTag.kindFor(stars)).isEqualTo(kind);
            for (var tag : RatingTag.values()) {
                assertThat(tag.fits(stars)).as(tag + " at " + stars).isEqualTo(tag.kind() == kind);
            }
        }
    }

    @Test
    void eachTagIsFoundByItsNameAndNothingElseIs() {
        for (var tag : RatingTag.values()) {
            assertThat(RatingTag.of(tag.key())).contains(tag);
        }
        assertThat(RatingTag.of("started-quickly")).contains(RatingTag.STARTED_QUICKLY);
        assertThat(RatingTag.of("FAST")).isEmpty();
        assertThat(RatingTag.of("rude")).isEmpty();
        assertThat(Arrays.stream(RatingTag.values()).map(RatingTag::key).distinct())
                .hasSize(RatingTag.values().length);
    }
}
