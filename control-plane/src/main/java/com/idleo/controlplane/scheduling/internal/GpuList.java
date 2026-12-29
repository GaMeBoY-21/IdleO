package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.hosts.HostRatings;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.messaging.Blocks;
import com.idleo.controlplane.sessions.GpuNeeds;
import com.idleo.controlplane.sessions.JobNeeds;
import com.idleo.controlplane.sessions.RenterTerms;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The laptops a renter sees and picks from (ADR 0087), from the same {@link Fleet} matching uses. Every figure is one the
 * laptop reported or we measured; one nobody has is null, never a guess.
 *
 * <p>A listing says nothing about whose laptop it is: it has an id of its own, and no name, owner, city or address. Its country
 * is there only where {@link #ENOUGH_TO_NAME} laptops listed share it, since one alone in its country is a person.
 */
@Component
class GpuList {

    /** Fewer laptops than this from one country, and none of them says so. */
    static final int ENOUGH_TO_NAME = 3;

    /** How many billions of 32-bit calculations a second make one point of the speed score. */
    private static final double GFLOPS_A_POINT = 100;

    static final String FREE = "free";
    static final String IN_USE = "in-use";
    static final String PAUSED = "paused";

    private final Fleet fleet;
    private final Blocks blocks;
    private final HostRatings ratings;
    private final JobNeeds jobs;

    GpuList(Fleet fleet, Blocks blocks, HostRatings ratings, JobNeeds jobs) {
        this.fleet = fleet;
        this.blocks = blocks;
        this.ratings = ratings;
        this.jobs = jobs;
    }

    /**
     * One laptop's GPU, as a renter sees it. What its app didn't report or nothing measured is null.
     *
     * @param id what to rent it by: the listing's own, never the host's
     * @param state {@code free} now, {@code in-use} by someone's job, or {@code paused}: its owner is using it, or it's too warm
     *     or updating
     * @param pricePerHour in minor units of {@code currency}, the renter's
     * @param speed how fast it calculates, higher is faster: measured on this laptop by its app's own test, a minute and more of
     *     CUDA work
     * @param speedMeasuredOn the day it was measured
     * @param reliability {@code good}, {@code fair}, or {@code new} with too few sessions to say
     * @param rating renters' average, from 1 to 5, once 5 have rated it
     * @param ratings how many ratings that is, rounded down to a multiple of 5
     * @param memoryMb the laptop's own memory
     * @param jobMemoryMb the most memory a job gets on it: what it lends, up to the most any job is given
     * @param freeDiskMb what a job can use, beyond what its owner keeps
     * @param cuda the newest CUDA its driver runs
     * @param country where it is, by its two letters, when at least 3 laptops listed are there
     * @param runs the templates it can run, before what a renter brings
     */
    @Schema(name = "GpuListing")
    record Gpu(
            UUID id,
            String model,
            int gpuMemoryMb,

            @Schema(allowableValues = {FREE, IN_USE, PAUSED})
            String state,

            long pricePerHour,
            String currency,
            @Nullable Integer speed,
            @Nullable LocalDate speedMeasuredOn,

            @Schema(allowableValues = {"good", "fair", "new"})
            String reliability,

            @Nullable BigDecimal rating,
            @Nullable Integer ratings,
            @Nullable Integer downloadKbps,
            @Nullable Integer uploadKbps,
            @Nullable String cpu,
            @Nullable Integer cpuCores,
            @Nullable Integer memoryMb,
            @Nullable Integer jobMemoryMb,
            @Nullable Integer freeDiskMb,
            @Nullable String cuda,
            @Nullable String country,
            List<String> runs) {}

    /** A listing with what sorting and picking need besides. */
    record Listed(Gpu gpu, CandidateFinder.Looked looked, HourlyPrice price) {
        SchedulableHosts.Candidate candidate() {
            return looked.candidate();
        }

        boolean free() {
            return gpu.state().equals(FREE);
        }
    }

    /** @param known whether we could tell which laptops are online: an empty list says nothing when not */
    record Seen(List<Listed> gpus, boolean known) {}

    /**
     * Everything online this renter may rent, by what they'd pay for it: not their own, nor one of someone blocked either way,
     * nor our own test machine, which is no one's to rent.
     */
    Seen seenBy(UUID renterId, RenterTerms terms) {
        return seen(fleet.recent(), renterId, terms);
    }

    Seen seen(Fleet.View view, UUID renterId, RenterTerms terms) {
        var blocked = blocks.of(renterId);
        var online = view.hosts().stream()
                .filter(host -> host.agent() != null)
                .filter(host -> host.candidate().testRenterId() == null
                        && host.candidate().openTo(renterId)
                        && !blocked.contains(host.candidate().ownerId())
                        && terms.allow(
                                host.candidate().price(), host.candidate().country()))
                .toList();
        Map<String, Long> countries = online.stream()
                .map(host -> host.candidate().country())
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        var stars = ratings.of(
                online.stream().map(host -> host.candidate().hostId()).toList());
        var all = jobs.all();
        return new Seen(
                online.stream()
                        .map(host -> listed(
                                view,
                                host,
                                terms,
                                stars.get(host.candidate().hostId()),
                                countries.get(host.candidate().country()) >= ENOUGH_TO_NAME,
                                all))
                        .toList(),
                view.presenceKnown());
    }

    private static Listed listed(
            Fleet.View view,
            Fleet.Host host,
            RenterTerms terms,
            HostRatings.@Nullable Rating rating,
            boolean namesCountry,
            List<JobNeeds.Job> jobs) {
        var looked = CandidateFinder.look(view, host);
        var laptop = looked.candidate();
        var facts = laptop.facts();
        var price = terms.priceOf(laptop.price());
        var freeDisk = looked.freeDiskMb();
        var lends = GpuNeeds.lends(facts);
        int most = jobs.stream().mapToInt(JobNeeds.Job::mostMemoryMb).max().orElse(0);
        return new Listed(
                new Gpu(
                        laptop.listingId(),
                        laptop.gpuModel(),
                        laptop.gpuVramMb(),
                        looked.free() ? FREE : CandidateFinder.busy(view, host) ? IN_USE : PAUSED,
                        price.perHour().minorUnits(),
                        price.perHour().currencyCode(),
                        facts.gflops() == null ? null : Integer.valueOf(speedOf(facts.gflops())),
                        facts.measuredAt() == null ? null : LocalDate.ofInstant(facts.measuredAt(), ZoneOffset.UTC),
                        facts.reliability(),
                        rating == null ? null : rating.averageStars(),
                        rating == null ? null : rating.countAtLeast(),
                        facts.downloadKbps(),
                        facts.uploadKbps(),
                        facts.cpu(),
                        facts.cpuCores(),
                        facts.memoryMb(),
                        lends == null ? null : Integer.valueOf(Math.min(lends, most)),
                        freeDisk == null ? null : Integer.valueOf(Math.max(0, freeDisk)),
                        facts.cudaVersion(),
                        namesCountry ? laptop.country() : null,
                        jobs.stream()
                                .filter(job ->
                                        job.needs().missing(laptop, freeDisk).isEmpty())
                                .map(JobNeeds.Job::templateId)
                                .toList()),
                looked,
                price);
    }

    /** The speed score a measured rate comes to: higher is faster. */
    static int speedOf(double gflops) {
        return Math.max(1, (int) Math.round(gflops / GFLOPS_A_POINT));
    }

    /**
     * Up to {@code most} laptops free now that could take the job instead of {@code wanted}: the same GPU first, then the
     * nearest in GPU memory, then in price.
     */
    List<Gpu> similar(UUID renterId, SchedulableHosts.Candidate wanted, GpuNeeds needs, RenterTerms terms, int most) {
        long price = terms.priceOf(wanted.price()).perHour().minorUnits();
        return seenBy(renterId, terms).gpus().stream()
                .filter(Listed::free)
                .filter(other -> !other.candidate().hostId().equals(wanted.hostId()))
                .filter(other -> needs.missing(other.candidate(), other.looked().freeDiskMb())
                        .isEmpty())
                .sorted(Comparator.comparing(
                                (Listed other) -> !other.gpu().model().equals(wanted.gpuModel()))
                        .thenComparingInt(other -> Math.abs(other.gpu().gpuMemoryMb() - wanted.gpuVramMb()))
                        .thenComparingLong(other -> Math.abs(other.gpu().pricePerHour() - price))
                        .thenComparing(other -> other.gpu().id()))
                .limit(most)
                .map(Listed::gpu)
                .toList();
    }
}
