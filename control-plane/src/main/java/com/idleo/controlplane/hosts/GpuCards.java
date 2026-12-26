package com.idleo.controlplane.hosts;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Which NVIDIA cards may host, and the GPU memory classes (ADR 0085): {@code api/gpu-classes.json}, the one copy of the
 * rule, which the agent and its setup app read too ({@code cards.rs}). A card may host if its driver says a CUDA compute
 * capability of 7.5 (Turing) or higher and it has the smallest class's memory. The agent reports only such cards, and
 * the control plane asks again here, since it's what decides which job goes where.
 */
public final class GpuCards {

    private static final Pattern CAPABILITY = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})");

    /** The classes, in GB, smallest first. */
    public static final List<Integer> CLASSES_GB;

    /** What a class asks for, for each of its GB. */
    public static final int MB_PER_GB;

    /**
     * A row of {@code hosts.host_gpus g} that may host, in SQL. A capability that's missing or can't be read doesn't count: a
     * card is never guessed at.
     */
    public static final String MAY_HOST;

    static {
        try (var in = new ClassPathResource("api/gpu-classes.json").getInputStream()) {
            var rule = JsonMapper.builder().build().readTree(in);
            var classes = new ArrayList<Integer>();
            rule.path("classesGb").forEach(gb -> classes.add(gb.asInt()));
            var least = CAPABILITY.matcher(rule.path("minimumComputeCapability").asString());
            if (classes.isEmpty() || !least.matches()) {
                throw new IllegalStateException("api/gpu-classes.json names no class, or no compute capability");
            }
            CLASSES_GB = classes.stream().sorted().toList();
            MB_PER_GB = rule.path("mbPerGb").asInt();
            MAY_HOST = """
                    (g.vram_mb >= %d
                     and case when g.compute_capability ~ '^[0-9]{1,3}[.][0-9]{1,3}$'
                              then cast(string_to_array(g.compute_capability, '.') as int[]) >= array[%s, %s]
                              else false end)""".formatted(CLASSES_GB.getFirst() * MB_PER_GB, least.group(1), least.group(2));
        } catch (IOException e) {
            throw new UncheckedIOException("api/gpu-classes.json isn't in the jar", e);
        }
    }

    private GpuCards() {}
}
