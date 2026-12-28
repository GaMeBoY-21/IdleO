package com.idleo.controlplane.hosts.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.SemanticVersion;
import com.idleo.controlplane.hosts.AgentVersions.State;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The four states a version of the Windows app can stand in (ADR 0094). */
class AgentVersionPolicyTests {

    private static final SemanticVersion MINIMUM = version("0.1.0");

    private static SemanticVersion version(String text) {
        return SemanticVersion.parse(text).orElseThrow();
    }

    private static State state(List<String> full, Map<String, AgentVersionPolicy.Mark> marks, String running) {
        var known = new AgentVersionPolicy.Known(
                marks, full.stream().map(AgentVersionPolicyTests::version).toList(), 0);
        return AgentVersionPolicy.judge(MINIMUM, known, running).state();
    }

    @Test
    void theLastThreeReleasesThatReachedEveryLaptopAreSupported() {
        var full = List.of("0.5.0", "0.4.0", "0.3.0", "0.2.0");
        assertThat(state(full, Map.of(), "0.6.0")).as("one still rolling out").isEqualTo(State.CURRENT);
        assertThat(state(full, Map.of(), "0.5.0")).isEqualTo(State.CURRENT);
        assertThat(state(full, Map.of(), "0.4.0")).isEqualTo(State.SUPPORTED);
        assertThat(state(full, Map.of(), "0.3.0")).isEqualTo(State.SUPPORTED);
        assertThat(state(full, Map.of(), "0.2.0")).isEqualTo(State.MUST_UPDATE);
    }

    @Test
    void withFewerThanThreeReleasesOnlyTheOldestSupportedOneAndTheMarksSayNo() {
        assertThat(state(List.of(), Map.of(), "0.1.0")).isEqualTo(State.CURRENT);
        assertThat(state(List.of("0.3.0", "0.2.0"), Map.of(), "0.1.0")).isEqualTo(State.SUPPORTED);
        assertThat(state(List.of(), Map.of(), "0.0.9")).isEqualTo(State.MUST_UPDATE);
        assertThat(state(List.of(), Map.of(), "not-a-version")).isEqualTo(State.MUST_UPDATE);
    }

    @Test
    void aMarkWinsOverTheReleases() {
        var marks = Map.of("0.5.0", new AgentVersionPolicy.Mark("0.5.0", State.BLOCKED, "It drops jobs."));
        assertThat(state(List.of("0.5.0"), marks, "0.5.0")).isEqualTo(State.BLOCKED);
        assertThat(State.BLOCKED.takesJobs()).isFalse();
        assertThat(State.MUST_UPDATE.takesJobs()).isFalse();
        assertThat(State.SUPPORTED.takesJobs()).isTrue();
    }
}
