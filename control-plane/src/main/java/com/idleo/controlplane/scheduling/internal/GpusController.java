package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.sessions.JobNeeds;
import com.idleo.controlplane.sessions.RenterTerms;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The GPUs a renter can see and pick from (ADR 0087): {@code gpu} in {@code POST /v1/sessions} rents one. */
@RestController
@RequestMapping("/v1/gpus")
class GpusController {

    private static final int DEFAULT_PAGE = 60;
    private static final int MOST = 100;

    private final GpuList list;
    private final AccountProfiles profiles;
    private final ExchangeRates rates;
    private final JobNeeds jobs;

    GpusController(GpuList list, AccountProfiles profiles, ExchangeRates rates, JobNeeds jobs) {
        this.list = list;
        this.profiles = profiles;
        this.rates = rates;
        this.jobs = jobs;
    }

    /**
     * A page of the GPUs that match.
     *
     * @param total how many match, and {@code online} how many there are with no filter at all
     * @param known whether we could tell which laptops are online: when false, an empty list says nothing
     * @param models every GPU online, and {@code countries} every country named, for choosing filters from
     * @param nextOffset the {@code offset} of the next page; null on the last one
     */
    record GpuPage(
            List<GpuList.Gpu> gpus,
            int total,
            int online,
            boolean known,
            List<String> models,
            List<String> countries,
            @Nullable Integer nextOffset) {}

    /**
     * The GPUs online now. {@code templateId} keeps the ones that can run that template. {@code sort} is {@code best} (the
     * default: price, reliability, internet and what's downloaded already, as matching weighs them), {@code price}, {@code
     * fastest}, {@code value} (the most speed for the price), {@code memory} or {@code reliable}; a figure nobody has sorts
     * last, and a filter on one leaves out laptops that didn't report it.
     */
    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping
    GpuPage list(
            @AuthenticationPrincipal CurrentUser user,
            @RequestParam(defaultValue = "false") boolean free,
            @RequestParam(required = false) @Nullable String model,
            @RequestParam(required = false) @Schema(minimum = "1") @Nullable Integer minGpuMemoryMb,
            @RequestParam(required = false) @Schema(minimum = "1") @Nullable Long maxPricePerHour,
            @RequestParam(required = false) @Schema(allowableValues = {"good", "fair", "new"}) @Nullable
                    String reliability,
            @RequestParam(required = false) @Schema(minimum = "1") @Nullable Integer minDownloadKbps,
            @RequestParam(required = false) @Schema(minimum = "1") @Nullable Integer minCpuCores,
            @RequestParam(required = false) @Schema(minimum = "1") @Nullable Integer minMemoryMb,
            @RequestParam(required = false) @Schema(minimum = "1") @Nullable Integer minFreeDiskMb,
            @RequestParam(required = false) @Nullable String country,
            @RequestParam(required = false) @Nullable String minCuda,
            @RequestParam(required = false) @Nullable String templateId,
            @RequestParam(defaultValue = "best")
                    @Schema(allowableValues = {"best", "price", "fastest", "value", "memory", "reliable"})
                    String sort,
            @RequestParam(defaultValue = "0") @Schema(minimum = "0") int offset,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE) @Schema(minimum = "1", maximum = "" + MOST) int limit) {
        if (offset < 0) {
            throw ApiProblem.invalid("offset", "must be at least 0.");
        }
        if (limit < 1 || limit > MOST) {
            throw ApiProblem.invalid("limit", "must be from 1 to " + MOST + ".");
        }
        var job = templateId == null
                ? null
                : jobs.all().stream()
                        .filter(one -> one.templateId().equals(templateId))
                        .findFirst()
                        .orElseThrow(
                                () -> ApiProblem.invalid("templateId", "There is no template " + templateId + "."));
        int[] cuda = minCuda == null ? null : version(minCuda);
        var seen = list.seenBy(user.id(), RenterTerms.browsing(profiles.of(user.id()), rates));
        Predicate<GpuList.Gpu> wanted = gpu -> (!free || gpu.state().equals(GpuList.FREE))
                && (model == null || gpu.model().equalsIgnoreCase(model.strip()))
                && atLeast(gpu.gpuMemoryMb(), minGpuMemoryMb)
                && (maxPricePerHour == null || gpu.pricePerHour() <= maxPricePerHour)
                && (reliability == null || gpu.reliability().equals(reliability))
                && atLeast(gpu.downloadKbps(), minDownloadKbps)
                && atLeast(gpu.cpuCores(), minCpuCores)
                && atLeast(gpu.memoryMb(), minMemoryMb)
                && atLeast(gpu.freeDiskMb(), minFreeDiskMb)
                && (country == null || country.equalsIgnoreCase(gpu.country()))
                && (cuda == null || newEnough(gpu.cuda(), cuda))
                && (templateId == null || gpu.runs().contains(templateId));
        var found = seen.gpus().stream()
                .filter(listed -> wanted.test(listed.gpu()))
                .sorted(order(sort, seen.gpus(), job))
                .map(GpuList.Listed::gpu)
                .toList();
        int end = (int) Math.min((long) offset + limit, found.size());
        return new GpuPage(
                offset >= found.size() ? List.of() : found.subList(offset, end),
                found.size(),
                seen.gpus().size(),
                seen.known(),
                seen.gpus().stream()
                        .map(listed -> listed.gpu().model())
                        .distinct()
                        .sorted()
                        .toList(),
                seen.gpus().stream()
                        .map(listed -> listed.gpu().country())
                        .filter(Objects::nonNull)
                        .distinct()
                        .sorted()
                        .toList(),
                end < found.size() ? end : null);
    }

    /** One GPU as it is now, free or not; not-found once it's offline. */
    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping("/{id}")
    GpuList.Gpu get(@AuthenticationPrincipal CurrentUser user, @PathVariable UUID id) {
        return list.seenBy(user.id(), RenterTerms.browsing(profiles.of(user.id()), rates)).gpus().stream()
                .map(GpuList.Listed::gpu)
                .filter(gpu -> gpu.id().equals(id))
                .findFirst()
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "This GPU isn't online."));
    }

    private static boolean atLeast(@Nullable Integer figure, @Nullable Integer least) {
        return least == null || (figure != null && figure >= least);
    }

    private static int[] version(String text) {
        var parts = text.strip().split("\\.", -1);
        try {
            if (parts.length <= 2 && text.length() <= 8) {
                return new int[] {Integer.parseInt(parts[0]), parts.length == 1 ? 0 : Integer.parseInt(parts[1])};
            }
        } catch (NumberFormatException e) {
            // Said below.
        }
        throw ApiProblem.invalid("minCuda", "must be a CUDA version, such as 12.4.");
    }

    private static boolean newEnough(@Nullable String cuda, int[] least) {
        if (cuda == null || !cuda.matches("\\d{1,3}(\\.\\d{1,3})?.*")) {
            return false;
        }
        var parts = cuda.split("[^0-9]+");
        int major = Integer.parseInt(parts[0]);
        int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
        return major > least[0] || (major == least[0] && minor >= least[1]);
    }

    /** Free ones first in every order; what's equal stays put by id, so a page never repeats a listing. */
    private static Comparator<GpuList.Listed> order(String sort, List<GpuList.Listed> all, JobNeeds.@Nullable Job job) {
        Comparator<GpuList.Listed> by = switch (sort) {
            case "best" -> {
                var most = all.stream()
                        .map(GpuList.Listed::price)
                        .max(Comparator.naturalOrder())
                        .orElse(null);
                var image = job == null || job.image() == null ? null : Scoring.digest(job.image());
                yield highest(listed -> most == null
                        ? null
                        : Scoring.score(
                                listed.price(),
                                most,
                                listed.candidate().reliability(),
                                listed.candidate().bandwidth(),
                                image != null && listed.looked().cachedImages().contains(image)));
            }
            case "price" -> Comparator.comparing(GpuList.Listed::price);
            case "fastest" -> highest(listed -> speed(listed.gpu()));
            case "value" ->
                highest(listed -> listed.gpu().speed() == null
                        ? null
                        : speed(listed.gpu()) / listed.gpu().pricePerHour());
            case "memory" -> highest(listed -> (double) listed.gpu().gpuMemoryMb());
            case "reliable" -> highest(listed -> listed.candidate().reliability());
            default ->
                throw ApiProblem.invalid(
                        "sort", "must be best, price, fastest, value, memory or reliable, not " + sort + ".");
        };
        return Comparator.comparing((GpuList.Listed listed) -> !listed.free())
                .thenComparing(by)
                .thenComparing(GpuList.Listed::price)
                .thenComparing(listed -> listed.gpu().id());
    }

    private static @Nullable Double speed(GpuList.Gpu gpu) {
        return gpu.speed() == null ? null : Double.valueOf(gpu.speed());
    }

    private static Comparator<GpuList.Listed> highest(
            java.util.function.Function<GpuList.Listed, @Nullable Double> figure) {
        return Comparator.comparing(figure, Comparator.nullsLast(Comparator.<Double>reverseOrder()));
    }
}
