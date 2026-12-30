package com.idleo.controlplane.sessions;

import com.idleo.controlplane.CudaDrivers;
import com.idleo.controlplane.hosts.SchedulableHosts;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a job needs of a laptop, and the one answer to whether a laptop has it (ADR 0087): matching, quotes, the list of GPUs and
 * renting one of them all ask {@link #missing}, so a laptop the list says can run a job is never refused it.
 *
 * @param vramMb the least GPU memory
 * @param diskMb the free disk for its files, scratch space and own image
 * @param memoryMb the least memory its container needs; it gets what the laptop {@link #lends}, up to its template's most
 * @param cudaNeeded the CUDA version a renter's own image needs (ADR 0042); null when any driver runs it
 * @param secrets the job names secrets (ADR 0088), which only a laptop whose app gives them can run
 * @param pieces an input is kept in pieces (ADR 0104), which only a laptop whose app copies them can run
 */
public record GpuNeeds(
        int vramMb, int diskMb, int memoryMb, @Nullable String cudaNeeded, boolean secrets, boolean pieces) {

    /** A job that names no secret and reads no upload kept in pieces. */
    public GpuNeeds(int vramMb, int diskMb, int memoryMb, @Nullable String cudaNeeded) {
        this(vramMb, diskMb, memoryMb, cudaNeeded, false, false);
    }

    /** What Linux and the job runner keep for themselves of the Linux side's memory, in MB. */
    public static final int LINUX_KEEPS_MB = 1024;

    /**
     * The most memory one job gets on a laptop, in MB, worked out as its app does ({@code Limits::memory_to_offer_mb}): its
     * owner's share, held to what its Linux side has, less what Linux keeps. An app too old to say what Linux has is taken
     * to have half, which is what Windows gives it. Null when it has said nothing of its memory: it declines an offer it
     * can't take.
     */
    public static @Nullable Integer lends(SchedulableHosts.Facts facts) {
        var share = facts.jobMemoryMb() == null ? facts.memoryMb() : facts.jobMemoryMb();
        if (share == null) {
            return null;
        }
        var linux = facts.linuxMemoryMb();
        if (linux == null && facts.memoryMb() != null) {
            linux = facts.memoryMb() / 2;
        }
        return linux == null ? share : Integer.valueOf(Math.max(0, Math.min(share, linux - LINUX_KEEPS_MB)));
    }

    /** Why a job can't run on a laptop. */
    public enum Missing {
        GPU_MEMORY("gpu-memory", "its GPU has too little memory"),
        MEMORY("memory", "it lends jobs too little memory"),
        DISK("disk", "it has too little disk free"),
        DRIVER("driver", "its GPU driver is too old"),
        APP("app", "its IdleO app is too old to give a job secrets"),
        APP_PIECES("app", "its IdleO app is too old to copy files while they upload");

        private final String code;
        private final String words;

        Missing(String code, String words) {
            this.code = code;
            this.words = words;
        }

        public String code() {
            return code;
        }

        public String words() {
            return words;
        }
    }

    /** What a checked booking needs. */
    public static GpuNeeds of(SessionRequests.Checked checked) {
        return new GpuNeeds(
                checked.vramNeededMb(),
                checked.diskNeededMb(),
                checked.template().minMemoryMb(),
                checked.image() == null ? null : checked.image().cudaNeeded(),
                !checked.secrets().isEmpty(),
                checked.inPieces());
    }

    /**
     * What the laptop is short of; empty when it can run the job.
     *
     * @param freeDiskMb its free disk beyond what its owner keeps; null when it hasn't said, which is none
     */
    public List<Missing> missing(SchedulableHosts.Candidate laptop, @Nullable Integer freeDiskMb) {
        var missing = new ArrayList<Missing>();
        if (laptop.gpuVramMb() < vramMb) {
            missing.add(Missing.GPU_MEMORY);
        }
        var facts = laptop.facts();
        var lent = lends(facts);
        if (lent != null && lent < memoryMb) {
            missing.add(Missing.MEMORY);
        }
        if (freeDiskMb == null || freeDiskMb < diskMb) {
            missing.add(Missing.DISK);
        }
        if (cudaNeeded != null && !CudaDrivers.supports(laptop.gpuDriverVersion(), cudaNeeded)) {
            missing.add(Missing.DRIVER);
        }
        if (secrets && !facts.takesSecrets()) {
            missing.add(Missing.APP);
        }
        if (pieces && !facts.takesPieces()) {
            missing.add(Missing.APP_PIECES);
        }
        return missing;
    }
}
