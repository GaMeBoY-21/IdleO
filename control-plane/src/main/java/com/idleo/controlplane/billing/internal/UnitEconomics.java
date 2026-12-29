package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.billing.CostMeter.Usage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Whether sessions earn (ADR 0100): the arithmetic alone, over what the ledger and the meters say. Money is whole paise;
 * costs are added up in millionths of one and rounded once, per line.
 */
final class UnitEconomics {

    private UnitEconomics() {}

    /** What one machine did of a session: minutes charged and not given back, and what the ledger owes its owner. */
    record Slice(UUID hostId, @Nullable String gpuModel, int minutes, long hostPaise) {}

    /**
     * One session, in rupees.
     *
     * @param chargedPaise its price before GST, less everything given back
     * @param refundedPaise what was given back, already taken off {@code chargedPaise}
     * @param freeDrawn the free credit its charges drew, and {@code boughtDrawn} the bought, both with any GST
     * @param taxPaise the GST booked on it, whichever credit paid
     */
    record Session(
            UUID sessionId,
            @Nullable String service,
            List<Slice> slices,
            long chargedPaise,
            long refundedPaise,
            long freeDrawn,
            long boughtDrawn,
            long taxPaise,
            Usage usage) {}

    /** The prices a count is multiplied by, each in the unit its name says. */
    record Prices(
            long storageGbMonth,
            long storageMillionWrites,
            long emailThousand,
            long paymentFeeBps,
            long paymentFeeGstBps) {}

    /**
     * One line of the report.
     *
     * @param sessions how many it covers, a session on two machines counted under each
     * @param renterPaidPaise the price paid with bought credit: free credit isn't income
     * @param oursPaise the price less the hosts' share
     * @param gstOnFreePaise the GST we owe on what free credit paid for, which no one paid us
     * @param leftPaise what renters paid less the hosts' share, storage, email, payment fees and that GST
     */
    record Line(
            String key,
            long sessions,
            long minutes,
            long chargedPaise,
            long freeCreditPaise,
            long renterPaidPaise,
            long refundedPaise,
            long hostsPaise,
            long oursPaise,
            long storagePaise,
            long emailPaise,
            long paymentFeesPaise,
            long gstOnFreePaise,
            long leftPaise) {

        @Nullable
        Long leftPerSessionPaise() {
            return sessions == 0 ? null : Math.floorDiv(leftPaise, sessions);
        }

        @Nullable
        Long leftPerGpuHourPaise() {
            return minutes == 0 ? null : Math.floorDiv(leftPaise * 60, minutes);
        }
    }

    record Report(Line total, List<Line> byGpu, List<Line> byHost, List<Line> byService) {}

    private static final long MICRO = 1_000_000;

    /** A session's figures that fall to one of its machines. */
    private record Part(
            Session session,
            Slice slice,
            long charged,
            long free,
            long refunded,
            long gstOnFree,
            long storageMicro,
            long emailMicro,
            long feeMicro) {}

    static Report of(List<Session> sessions, Prices prices) {
        var parts = new ArrayList<Part>();
        sessions.forEach(session -> parts.addAll(parts(session, prices)));
        return new Report(
                line("", parts),
                grouped(
                        parts,
                        part -> part.slice().gpuModel() == null
                                ? ""
                                : part.slice().gpuModel()),
                grouped(parts, part -> part.slice().hostId().toString()),
                grouped(
                        parts,
                        part -> part.session().service() == null
                                ? ""
                                : part.session().service()));
    }

    private static List<Line> grouped(List<Part> parts, Function<Part, String> by) {
        var groups = new LinkedHashMap<String, List<Part>>();
        parts.forEach(part ->
                groups.computeIfAbsent(by.apply(part), key -> new ArrayList<>()).add(part));
        return groups.entrySet().stream()
                .map(group -> line(group.getKey(), group.getValue()))
                .sorted(Comparator.comparingLong(Line::chargedPaise).reversed().thenComparing(Line::key))
                .toList();
    }

    private static Line line(String key, List<Part> parts) {
        long sessions = parts.stream()
                .map(part -> part.session().sessionId())
                .distinct()
                .count();
        long minutes = sum(parts, part -> part.slice().minutes());
        long charged = sum(parts, Part::charged);
        long free = sum(parts, Part::free);
        long hosts = sum(parts, part -> part.slice().hostPaise());
        long storage = rounded(sum(parts, Part::storageMicro));
        long email = rounded(sum(parts, Part::emailMicro));
        long fees = rounded(sum(parts, Part::feeMicro));
        long gstOnFree = sum(parts, Part::gstOnFree);
        return new Line(
                key,
                sessions,
                minutes,
                charged,
                free,
                charged - free,
                sum(parts, Part::refunded),
                hosts,
                charged - hosts,
                storage,
                email,
                fees,
                gstOnFree,
                charged - free - hosts - storage - email - fees - gstOnFree);
    }

    private static List<Part> parts(Session session, Prices prices) {
        var slices = session.slices();
        long drawn = session.freeDrawn() + session.boughtDrawn();
        long free = drawn <= 0 ? 0 : share(session.chargedPaise(), session.freeDrawn(), drawn);
        long gstOnFree = drawn <= 0 ? 0 : share(Math.max(0, session.taxPaise()), session.freeDrawn(), drawn);
        var usage = session.usage();
        // byte-days at a price a GB-month: bytes x days x paise / (10^9 x 30), in millionths.
        long storage =
                usage.byteDays() * prices.storageGbMonth() / 30_000 + usage.writes() * prices.storageMillionWrites();
        long email = usage.emails() * prices.emailThousand() * 1_000;
        long fee = session.boughtDrawn() * prices.paymentFeeBps() * (10_000 + prices.paymentFeeGstBps()) / 100;
        // Money follows what each machine earned, and the minutes where nothing was earned by any.
        long earned = slices.stream().mapToLong(Slice::hostPaise).sum();
        long minutes = slices.stream().mapToLong(Slice::minutes).sum();
        var weights = slices.stream()
                .mapToLong(slice -> earned > 0 ? slice.hostPaise() : minutes > 0 ? slice.minutes() : 1)
                .toArray();
        var ours = split(session.chargedPaise() - earned, weights);
        var frees = split(free, weights);
        var refunds = split(session.refundedPaise(), weights);
        var storages = split(storage, weights);
        var emails = split(email, weights);
        var fees = split(fee, weights);
        var taxes = split(gstOnFree, weights);
        var parts = new ArrayList<Part>(slices.size());
        for (int i = 0; i < slices.size(); i++) {
            var slice = slices.get(i);
            parts.add(new Part(
                    session,
                    slice,
                    slice.hostPaise() + ours[i],
                    frees[i],
                    refunds[i],
                    taxes[i],
                    storages[i],
                    emails[i],
                    fees[i]));
        }
        return parts;
    }

    /** {@code whole} shared out by weight, to the unit: the parts add up to it. */
    private static long[] split(long whole, long[] weights) {
        var parts = new long[weights.length];
        long total = 0;
        for (var weight : weights) {
            total += weight;
        }
        long given = 0;
        long weighed = 0;
        for (int i = 0; i < weights.length; i++) {
            weighed += weights[i];
            long upTo = total == 0 ? 0 : share(whole, weighed, total);
            parts[i] = upTo - given;
            given = upTo;
        }
        return parts;
    }

    /** {@code whole × part ÷ all}, rounded half up; no overflow for any sum of money. */
    private static long share(long whole, long part, long all) {
        return java.math.BigInteger.valueOf(whole)
                .multiply(java.math.BigInteger.valueOf(part))
                .multiply(java.math.BigInteger.TWO)
                .add(java.math.BigInteger.valueOf(all))
                .divide(java.math.BigInteger.valueOf(all).multiply(java.math.BigInteger.TWO))
                .longValueExact();
    }

    static long rounded(long micro) {
        return Math.floorDiv(micro + MICRO / 2, MICRO);
    }

    private static long sum(List<Part> parts, java.util.function.ToLongFunction<Part> of) {
        return parts.stream().mapToLong(of).sum();
    }

    /**
     * The GPU-hours a month that pay {@code fixedPaise} at what {@code leftPaise} over {@code minutes} left an hour; null
     * when an hour leaves nothing, so no number of them does.
     */
    static @Nullable Long hoursToCover(long fixedPaise, long leftPaise, long minutes) {
        if (leftPaise <= 0 || minutes <= 0) {
            return null;
        }
        // fixed ÷ (left × 60 ÷ minutes), rounded up.
        return Math.floorDiv(fixedPaise * minutes + leftPaise * 60 - 1, leftPaise * 60);
    }

    static Map<String, Long> countedCost(Map<String, Long> counts, Map<String, Long> unitPaise) {
        var costs = new LinkedHashMap<String, Long>();
        counts.forEach((price, count) -> costs.put(
                price,
                price.equals("email")
                        ? share(count, unitPaise.getOrDefault("email-thousand", 0L), 1_000)
                        : count * unitPaise.getOrDefault(price, 0L)));
        return costs;
    }
}
