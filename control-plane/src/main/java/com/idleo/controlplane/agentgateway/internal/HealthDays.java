package com.idleo.controlplane.agentgateway.internal;

import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.agentgateway.SessionLosses;
import java.sql.Date;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Each laptop's days (ADR 0107): a day (UTC) adds up in Valkey, a minute at a time with the telemetry ring's point, and once
 * it's over becomes one row in PostgreSQL. So a laptop costs a Valkey write a minute and one database write a day, however
 * often it beats.
 */
@Component
class HealthDays {

    private static final Logger log = LoggerFactory.getLogger(HealthDays.class);

    static final String KEY_PREFIX = "agentgateway:health:";
    static final String DAYS = KEY_PREFIX + "days";
    /** Long enough that a day still becomes a row when the job couldn't run for a while. */
    static final Duration LIFETIME = Duration.ofDays(3);

    static final int SHOWN = 30;

    /**
     * Adds to a day: counts added, the greatest kept, and texts replaced. ARGV: the lifetime, the day's entry in the index,
     * then triples of how ({@code add}, {@code max} or {@code set}), field and value.
     */
    private static final RedisScript<Long> RECORD = RedisScript.of("""
            for i = 3, #ARGV, 3 do
              local how, field, value = ARGV[i], ARGV[i + 1], ARGV[i + 2]
              if how == 'add' then
                redis.call('HINCRBY', KEYS[1], field, value)
              elseif how == 'max' then
                local was = redis.call('HGET', KEYS[1], field)
                if not was or tonumber(value) > tonumber(was) then redis.call('HSET', KEYS[1], field, value) end
              else
                redis.call('HSET', KEYS[1], field, value)
              end
            end
            redis.call('PEXPIRE', KEYS[1], ARGV[1])
            redis.call('SADD', KEYS[2], ARGV[2])
            return 1
            """, Long.class);

    /** One day of one laptop. */
    record HealthDay(
            LocalDate date,
            @Nullable Integer tempMaxC,
            @Nullable Integer tempAvgC,
            @Nullable Integer powerAvgW,
            int minutesOnline,
            int minutesHot,
            int timesOffline,
            int sessionsLost,
            int selfTestsPassed,
            int selfTestsFailed,
            @Nullable Integer steadyGflops,
            @Nullable String agentVersion,
            @Nullable String driverVersion) {}

    private final StringRedisTemplate redis;
    private final JdbcClient jdbc;
    private final SessionLosses losses;
    private final OneAtATime oneAtATime;
    private final Clock clock;

    HealthDays(StringRedisTemplate redis, JdbcClient jdbc, SessionLosses losses, OneAtATime oneAtATime, Clock clock) {
        this.redis = redis;
        this.jdbc = jdbc;
        this.losses = losses;
        this.oneAtATime = oneAtATime;
        this.clock = clock;
    }

    /** A minute the laptop was connected: its hottest GPU, what its GPUs drew, and whether it was over its limit. */
    void minute(
            UUID hostId,
            @Nullable Integer tempC,
            @Nullable Integer powerW,
            boolean hot,
            String agentVersion,
            @Nullable String driverVersion) {
        var args = new ArrayList<String>(List.of("add", "minutes", "1", "add", "hot", hot ? "1" : "0"));
        if (tempC != null) {
            args.addAll(List.of(
                    "add", "temp_sum", tempC.toString(), "add", "temp_n", "1", "max", "temp_max", tempC.toString()));
        }
        if (powerW != null) {
            args.addAll(List.of("add", "power_sum", powerW.toString(), "add", "power_n", "1"));
        }
        args.addAll(List.of("set", "agent", agentVersion));
        if (driverVersion != null) {
            args.addAll(List.of("set", "driver", driverVersion));
        }
        record(hostId, args);
    }

    void selfTest(UUID hostId, boolean passed) {
        record(hostId, new ArrayList<>(List.of("add", passed ? "passed" : "failed", "1")));
    }

    void steady(UUID hostId, int gflops) {
        record(hostId, new ArrayList<>(List.of("set", "steady", Integer.toString(gflops))));
    }

    private void record(UUID hostId, List<String> args) {
        var day = today();
        var member = hostId + "|" + day;
        args.addAll(0, List.of(Long.toString(LIFETIME.toMillis()), member));
        redis.execute(RECORD, List.of(key(hostId, day), DAYS), args.toArray());
    }

    /** The host's last {@value #SHOWN} days, oldest first, today as it stands; a day it was never heard from isn't there. */
    List<HealthDay> days(UUID hostId) {
        var first = today().minusDays(SHOWN - 1);
        var days = new ArrayList<>(jdbc.sql("""
                        select * from agentgateway.health_days
                        where host_id = :hostId and day >= :first order by day
                        """)
                .param("hostId", hostId)
                .param("first", Date.valueOf(first))
                .query((rs, n) -> new HealthDay(
                        rs.getDate("day").toLocalDate(),
                        rs.getObject("temp_max_c", Integer.class),
                        rs.getObject("temp_avg_c", Integer.class),
                        rs.getObject("power_avg_w", Integer.class),
                        rs.getInt("minutes_online"),
                        rs.getInt("minutes_hot"),
                        rs.getInt("times_offline"),
                        rs.getInt("sessions_lost"),
                        rs.getInt("self_tests_passed"),
                        rs.getInt("self_tests_failed"),
                        rs.getObject("steady_gflops", Integer.class),
                        rs.getString("agent_version"),
                        rs.getString("driver_version")))
                .list());
        // Yesterday too while it waits for the job that writes it.
        for (var date : List.of(today().minusDays(1), today())) {
            if (days.stream().noneMatch(day -> day.date().equals(date))) {
                var waiting = redis.<String, String>opsForHash().entries(key(hostId, date));
                if (!waiting.isEmpty()) {
                    days.add(day(hostId, date, waiting));
                }
            }
        }
        return days;
    }

    @Scheduled(
            fixedDelayString = "${agentgateway.health-days.write-every:1h}",
            initialDelayString = "${agentgateway.health-days.write-every:1h}")
    void write() {
        try {
            oneAtATime.run("agentgateway:health-days", this::writeNow);
        } catch (RuntimeException e) {
            log.warn("The laptops' days couldn't be written; they wait in Valkey", e);
        }
    }

    /** Writes every day that is over, a row each. */
    void writeNow() {
        var waiting = redis.opsForSet().members(DAYS);
        if (waiting == null) {
            return;
        }
        var today = today();
        for (var member : waiting) {
            var parts = member.split("\\|", 2);
            var hostId = UUID.fromString(parts[0]);
            var date = LocalDate.parse(parts[1]);
            if (!date.isBefore(today)) {
                continue;
            }
            var entries = redis.<String, String>opsForHash().entries(key(hostId, date));
            if (!entries.isEmpty()) {
                insert(hostId, day(hostId, date, entries));
            }
            redis.delete(key(hostId, date));
            redis.opsForSet().remove(DAYS, member);
        }
    }

    private void insert(UUID hostId, HealthDay day) {
        jdbc.sql("""
                        insert into agentgateway.health_days
                            (host_id, day, temp_max_c, temp_avg_c, power_avg_w, minutes_online, minutes_hot,
                             times_offline, sessions_lost, self_tests_passed, self_tests_failed, steady_gflops,
                             agent_version, driver_version)
                        values (:hostId, :day, :tempMax, :tempAvg, :power, :online, :hot, :offline, :lost, :passed,
                                :failed, :steady, :agent, :driver)
                        on conflict do nothing
                        """)
                .param("hostId", hostId)
                .param("day", Date.valueOf(day.date()))
                .param("tempMax", day.tempMaxC())
                .param("tempAvg", day.tempAvgC())
                .param("power", day.powerAvgW())
                .param("online", day.minutesOnline())
                .param("hot", day.minutesHot())
                .param("offline", day.timesOffline())
                .param("lost", day.sessionsLost())
                .param("passed", day.selfTestsPassed())
                .param("failed", day.selfTestsFailed())
                .param("steady", day.steadyGflops())
                .param("agent", day.agentVersion())
                .param("driver", day.driverVersion())
                .update();
    }

    private HealthDay day(UUID hostId, LocalDate date, Map<String, String> entries) {
        Instant from = date.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant to = from.plus(Duration.ofDays(1));
        int offline = jdbc.sql("""
                        select count(*) from agentgateway.presence_changes
                        where host_id = :hostId and state = 'offline' and at >= :from and at < :to
                        """)
                .param("hostId", hostId)
                .param("from", java.sql.Timestamp.from(from))
                .param("to", java.sql.Timestamp.from(to))
                .query(Integer.class)
                .single();
        return new HealthDay(
                date,
                number(entries, "temp_max"),
                average(entries, "temp_sum", "temp_n"),
                average(entries, "power_sum", "power_n"),
                count(entries, "minutes"),
                count(entries, "hot"),
                offline,
                losses.lost(hostId, from, to),
                count(entries, "passed"),
                count(entries, "failed"),
                number(entries, "steady"),
                entries.get("agent"),
                entries.get("driver"));
    }

    private static @Nullable Integer number(Map<String, String> entries, String field) {
        var value = entries.get(field);
        return value == null ? null : Integer.valueOf(value);
    }

    private static int count(Map<String, String> entries, String field) {
        var value = number(entries, field);
        return value == null ? 0 : value;
    }

    private static @Nullable Integer average(Map<String, String> entries, String sum, String count) {
        int n = count(entries, count);
        return n == 0 ? null : (count(entries, sum) + n / 2) / n;
    }

    private LocalDate today() {
        return LocalDate.ofInstant(Instant.now(clock), ZoneOffset.UTC);
    }

    static String key(UUID hostId, LocalDate day) {
        return KEY_PREFIX + hostId + ":" + day;
    }
}
