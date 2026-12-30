package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.hosts.HostAgentReports.GpuHealth;
import com.idleo.controlplane.hosts.HostAgentReports.GpuSpeed;
import com.idleo.controlplane.hosts.HostAgentReports.Slowdown;
import com.idleo.controlplane.hosts.HostHealth;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Whether a laptop is healthy, not only present (ADR 0107): its steady speed against where a GPU of its model and power
 * limit should be, and, when it's short of that, what held it back. A GPU of the same model on other laptops is the best
 * measure of "should be"; with too few of those, the model's own figure ({@code api/gpu-speeds.json}).
 */
@Component
class GpuHealthChecks implements HostHealth {

    /** As many other laptops of a model before their median is what a GPU of it should do. */
    static final int ENOUGH_LAPTOPS = 5;
    /** The share of that median a healthy one keeps at least. */
    static final int HEALTHY_PERCENT = 85;
    /** A GPU this hot at the end was held back by heat, whatever its driver said. */
    static final int HOT_C = 87;
    /** Releases of NVIDIA's driver this far behind the newest seen are old. */
    static final int OLD_BY = 15;

    enum Verdict {
        HEALTHY("Healthy: it keeps the speed a GPU like it should."),
        HEAT("Slowed by heat. Clear its vents and stand it on a hard surface or a cooling pad."),
        BATTERY("Slowed by its power supply. Use the charger it came with, plugged into the wall."),
        POWER_LIMIT("Slowed by its power limit. Set the performance mode in your laptop maker's app."),
        OTHER_PROGRAM("Slowed by another program using the GPU. Close it when you're away."),
        OLD_DRIVER("Slowed, and its NVIDIA driver is old. Update it from the NVIDIA app."),
        SLOW("Slower than it should be. Restart it, close other programs and keep its vents clear."),
        UNKNOWN("Measured. There's nothing to compare this GPU with yet.");

        final String note;

        Verdict(String note) {
            this.note = note;
        }

        String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Verdict of(String code) {
            return valueOf(code.toUpperCase(Locale.ROOT));
        }
    }

    /**
     * @param floorGflops the least a healthy GPU of this model keeps; null when nothing says
     * @param newestDriver the newest driver's release number seen on any laptop
     */
    record Expected(@Nullable Integer floorGflops, @Nullable Integer newestDriver) {}

    private final JdbcClient jdbc;
    private final GpuSpeeds speeds;
    private final Clock clock;

    GpuHealthChecks(JdbcClient jdbc, GpuSpeeds speeds, Clock clock) {
        this.jdbc = jdbc;
        this.speeds = speeds;
        this.clock = clock;
    }

    static Verdict decide(GpuHealth health, Expected expected) {
        if (health.steadyGflops() == 0) {
            return Verdict.HEAT;
        }
        var floor = expected.floorGflops();
        if (floor != null && health.steadyGflops() >= floor) {
            return Verdict.HEALTHY;
        }
        // With nothing to compare with, one that kept four fifths of its first minute's speed isn't called slow.
        if (floor == null && health.steadyGflops() * 100L >= health.firstMinuteGflops() * 80L) {
            return Verdict.UNKNOWN;
        }
        if (health.slowedBy().contains(Slowdown.HEAT) || health.maxTempC() >= HOT_C) {
            return Verdict.HEAT;
        }
        if (health.slowedBy().contains(Slowdown.BATTERY)) {
            return Verdict.BATTERY;
        }
        var limit = health.powerLimitW();
        var usual = health.defaultPowerLimitW();
        if (limit != null && usual != null && limit * 10L < usual * 9L) {
            return Verdict.POWER_LIMIT;
        }
        if (health.slowedBy().contains(Slowdown.OTHER_PROGRAM)) {
            return Verdict.OTHER_PROGRAM;
        }
        var driver = release(health.driverVersion());
        if (driver != null && expected.newestDriver() != null && driver + OLD_BY < expected.newestDriver()) {
            return Verdict.OLD_DRIVER;
        }
        // A laptop's GPU sits at its power cap whenever it works hard: a cause only once nothing else explains it.
        return health.slowedBy().contains(Slowdown.POWER_LIMIT) ? Verdict.POWER_LIMIT : Verdict.SLOW;
    }

    /** "566.36" is release 566. */
    private static @Nullable Integer release(String driverVersion) {
        var dot = driverVersion.indexOf('.');
        var major = dot < 0 ? driverVersion : driverVersion.substring(0, dot);
        return major.matches("\\d{1,6}") ? Integer.valueOf(major) : null;
    }

    /** Keeps the measurement with its verdict, and its steady speed as the figure renters compare. */
    @Transactional
    void record(UUID hostId, GpuHealth health) {
        var model = jdbc.sql("""
                        select model from hosts.host_gpus
                        where host_id = :hostId and gpu_uuid = :gpu and gone_at is null
                        """)
                .param("hostId", hostId)
                .param("gpu", health.gpuUuid())
                .query(String.class)
                .optional();
        if (model.isEmpty()) {
            return;
        }
        var verdict = decide(health, expected(hostId, model.get(), health));
        jdbc.sql("""
                        insert into hosts.gpu_health
                            (host_id, gpu_uuid, measured_at, first_minute_gflops, steady_gflops, method, seconds,
                             start_temp_c, max_temp_c, first_clock_mhz, steady_clock_mhz, power_w, power_limit_w,
                             default_power_limit_w, slowed_by, driver_version, verdict)
                        values (:hostId, :gpu, :now, :first, :steady, :method, :seconds, :start, :max, :firstClock,
                                :steadyClock, :power, :limit, :usual, string_to_array(:slowed, ','), :driver, :verdict)
                        on conflict do nothing
                        """)
                .param("hostId", hostId)
                .param("gpu", health.gpuUuid())
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("first", health.firstMinuteGflops())
                .param("steady", health.steadyGflops())
                .param("method", health.method())
                .param("seconds", health.seconds())
                .param("start", health.startTempC())
                .param("max", health.maxTempC())
                .param("firstClock", health.firstClockMhz())
                .param("steadyClock", health.steadyClockMhz())
                .param("power", health.powerW())
                .param("limit", health.powerLimitW())
                .param("usual", health.defaultPowerLimitW())
                .param(
                        "slowed",
                        health.slowedBy().stream()
                                .map(cause -> cause.name().toLowerCase(Locale.ROOT))
                                .sorted()
                                .collect(java.util.stream.Collectors.joining(",")))
                .param("driver", health.driverVersion())
                .param("verdict", verdict.code())
                .update();
        if (health.steadyGflops() > 0) {
            speeds.measured(
                    hostId, new GpuSpeed(health.gpuUuid(), health.steadyGflops(), health.method(), health.seconds()));
        }
    }

    private Expected expected(UUID hostId, String model, GpuHealth health) {
        var fleet = jdbc.sql("""
                        select count(*), percentile_disc(0.5) within group (order by s.steady_gflops)
                        from (
                            select distinct on (h.host_id, h.gpu_uuid) h.steady_gflops, h.power_limit_w
                            from hosts.gpu_health h
                            join hosts.host_gpus g on g.host_id = h.host_id and g.gpu_uuid = h.gpu_uuid
                            where g.model = :model and h.method = :method and h.host_id <> :hostId
                              and h.steady_gflops > 0
                            order by h.host_id, h.gpu_uuid, h.measured_at desc
                        ) s
                        where cast(:limit as integer) is null or s.power_limit_w is null
                           or abs(s.power_limit_w - cast(:limit as integer)) <= 10
                        """)
                .param("model", model)
                .param("method", health.method())
                .param("hostId", hostId)
                .param("limit", health.powerLimitW())
                .query((rs, n) -> rs.getInt(1) >= ENOUGH_LAPTOPS ? (long) rs.getInt(2) * HEALTHY_PERCENT / 100 : null)
                .optional()
                .map(Long::intValue)
                .or(() -> {
                    var least = GpuSpeeds.least(model);
                    return least.isPresent() ? Optional.of(least.getAsInt()) : Optional.empty();
                });
        var newest = jdbc.sql("""
                        select max(cast(split_part(driver_version, '.', 1) as integer)) from hosts.host_gpus
                        where gone_at is null and driver_version ~ '^[0-9]{1,6}([.]|$)'
                        """).query(Integer.class).optional();
        return new Expected(fleet.orElse(null), newest.orElse(null));
    }

    @Override
    public Optional<HealthMeasurement> latest(UUID hostId) {
        return jdbc.sql("""
                        select measured_at, first_minute_gflops, steady_gflops, max_temp_c, steady_clock_mhz, power_w,
                               power_limit_w, verdict
                        from hosts.gpu_health where host_id = :hostId order by measured_at desc limit 1
                        """)
                .param("hostId", hostId)
                .query((rs, n) -> {
                    var verdict = Verdict.of(rs.getString("verdict"));
                    return new HealthMeasurement(
                            rs.getTimestamp("measured_at").toInstant(),
                            rs.getInt("first_minute_gflops"),
                            rs.getInt("steady_gflops"),
                            rs.getInt("max_temp_c"),
                            rs.getInt("steady_clock_mhz"),
                            rs.getObject("power_w", Integer.class),
                            rs.getObject("power_limit_w", Integer.class),
                            verdict.code(),
                            verdict.note);
                })
                .optional();
    }
}
