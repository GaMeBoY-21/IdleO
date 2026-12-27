package com.idleo.controlplane.sessions;

import com.idleo.controlplane.hosts.GpuCards;
import java.util.List;

/**
 * The GPU memory classes renters choose between (ADR 0022, ADR 0085), from {@code api/gpu-classes.json}. A GPU sold as 8 GB reports a little
 * under 8,192 MB (an RTX 4060 Laptop reports 8,188, an RTX 4080 Laptop 12,282 for 12 GB), so a class asks for its
 * size in thousands of MB, which every card of the class has.
 */
public final class GpuClasses {

    /** The classes, in GB, smallest first. */
    public static final List<Integer> GB = GpuCards.CLASSES_GB;

    private GpuClasses() {}

    /** What a class asks for, in MB. */
    public static int mb(int gb) {
        return gb * GpuCards.MB_PER_GB;
    }

    /** What the largest class a GPU of {@code mb} belongs to asks for: 8,000 for an 8,188 MB one; {@code mb} below them all. */
    public static int classOf(int mb) {
        return GB.stream()
                .map(GpuClasses::mb)
                .filter(size -> size <= mb)
                .reduce((smaller, larger) -> larger)
                .orElse(mb);
    }

    /** The smallest class with at least {@code mb}; {@code mb} itself when it's above every class. */
    public static int roundUp(int mb) {
        return GB.stream()
                .map(GpuClasses::mb)
                .filter(size -> size >= mb)
                .findFirst()
                .orElse(mb);
    }
}
