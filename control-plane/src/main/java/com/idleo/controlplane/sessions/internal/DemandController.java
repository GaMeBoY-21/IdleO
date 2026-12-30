package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * When renters want a GPU of this much memory (ADR 0058, the host site's "Demand for your GPU"), from the last 28 days'
 * bookings that one could have run: asked, served, and the gap, the ones that ended without a host (ADR 0056's unmet
 * demand), by hour of the day where the owner is, with how long those served ran and how many listed laptops could have
 * run them, which is what a week at an owner's hours is worked out from (ADR 0107). Counts only, of everyone's bookings; never who, or what they ran. With too few
 * bookings to say anything ({@link #ENOUGH}), it says so rather than draw a pattern from noise.
 */
@RestController
@ConditionalOnWebApplication
class DemandController {

    static final Duration WINDOW = Duration.ofDays(28);
    /** Fewer bookings than this in the window and {@code enough} is false: the hours would be noise. */
    static final int ENOUGH = 20;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountProfiles profiles;
    private final SchedulableHosts hosts;

    DemandController(JdbcClient jdbc, Clock clock, AccountProfiles profiles, SchedulableHosts hosts) {
        this.hosts = hosts;
        this.profiles = profiles;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * @param hour 0 to 23, in the account's time zone
     * @param asked bookings that this GPU had the memory for
     * @param served those that ran
     * @param unmet those that ended without a host
     * @param minutes how long those that ran were running, in minutes
     */
    record DemandHour(int hour, long asked, long served, long unmet, long minutes) {}

    /**
     * @param vramMb the GPU's memory, as asked
     * @param days how far back, in days
     * @param enough whether there were enough bookings to read anything from the hours
     * @param laptops listed laptops with at least that memory, which share this demand
     */
    record Demand(
            int vramMb,
            int days,
            long asked,
            long served,
            long unmet,
            boolean enough,
            List<DemandHour> hours,
            long laptops) {}

    @NeedsKeyScope(KeyScope.GPU_READ)
    @GetMapping("/v1/demand")
    Demand demand(@AuthenticationPrincipal CurrentUser user, @RequestParam int vramMb) {
        if (vramMb < 1 || vramMb > 1_000_000) {
            throw ApiProblem.invalid("vramMb", "must be from 1 to 1000000.");
        }
        var now = Instant.now(clock);
        var from = Timestamp.from(now.minus(WINDOW));
        var zone = profiles.of(user.id()).zone().getId();
        var unmet = new HashMap<Integer, Long>();
        jdbc.sql("""
                        select extract(hour from asked_at at time zone :zone)::int as hour, count(*) as n
                        from sessions.unmet_bookings where asked_at >= :from and gpu_class_mb <= :vram group by 1
                        """)
                .param("zone", zone)
                .param("from", from)
                .param("vram", vramMb)
                .query(rs -> {
                    unmet.put(rs.getInt("hour"), rs.getLong("n"));
                });
        var asked = new long[24];
        var served = new long[24];
        var minutes = new long[24];
        jdbc.sql("""
                        select extract(hour from s.created_at at time zone :zone)::int as hour, count(*) as asked,
                               count(s.started_at) as served, coalesce(sum(ran.seconds), 0)::bigint / 60 as minutes
                        from sessions.sessions s
                        left join lateral (
                            select sum(extract(epoch from coalesce(a.ended_at, :now) - a.running_at)) as seconds
                            from sessions.attempts a
                            where a.session_id = s.id and a.running_at is not null) ran on true
                        where s.created_at >= :from and s.vram_needed_mb <= :vram
                        group by 1
                        """)
                .param("now", Timestamp.from(now))
                .param("zone", zone)
                .param("from", from)
                .param("vram", vramMb)
                .query(rs -> {
                    asked[rs.getInt("hour")] = rs.getLong("asked");
                    served[rs.getInt("hour")] = rs.getLong("served");
                    minutes[rs.getInt("hour")] = rs.getLong("minutes");
                });
        var hours = new ArrayList<DemandHour>();
        long totalAsked = 0;
        long totalServed = 0;
        long totalUnmet = 0;
        for (int hour = 0; hour < 24; hour++) {
            long gap = unmet.getOrDefault(hour, 0L);
            hours.add(new DemandHour(hour, asked[hour], served[hour], gap, minutes[hour]));
            totalAsked += asked[hour];
            totalServed += served[hour];
            totalUnmet += gap;
        }
        var laptops = hosts.listedForBatch().stream()
                .filter(laptop -> laptop.testRenterId() == null && laptop.gpuVramMb() >= vramMb)
                .count();
        return new Demand(
                vramMb,
                (int) WINDOW.toDays(),
                totalAsked,
                totalServed,
                totalUnmet,
                totalAsked >= ENOUGH,
                hours,
                laptops);
    }
}
