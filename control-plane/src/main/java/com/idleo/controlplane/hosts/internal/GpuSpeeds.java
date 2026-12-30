package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.WorkQueue;
import com.idleo.controlplane.hosts.HostAgentReports;
import com.idleo.controlplane.identity.AuditTrail;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * How fast each laptop's GPU calculates (ADR 0087): measured by its app's full self-test, a minute and more of real CUDA work,
 * and nothing else. The last measurement is kept, with its method and when we got it, on our clock.
 *
 * <p>The app runs on its owner's machine, so its word is checked against what the model can do ({@code api/gpu-speeds.json}): a
 * figure no such GPU reaches, one far too low for it, or a model we have no figure for, waits for an admin in the host-quality
 * queue, and renters read "Not measured yet" until one says so.
 */
@Component
class GpuSpeeds {

    static final String SHOWN = "shown";
    static final String HELD = "held";
    static final String HIDDEN = "hidden";

    /** What a model can do, in billions of 32-bit calculations a second. */
    record Range(int least, int most) {}

    /** One GPU's last measurement. */
    record Speed(
            String gpuUuid,
            int gflops,
            int method,
            int seconds,
            Instant measuredAt,
            String state,
            @Nullable String why) {}

    private static final Map<String, Range> MODELS = models();

    private final JdbcClient jdbc;
    private final AuditTrail audit;
    private final Clock clock;

    GpuSpeeds(JdbcClient jdbc, AuditTrail audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    private static Map<String, Range> models() {
        try (var in = new ClassPathResource("api/gpu-speeds.json").getInputStream()) {
            var file = JsonMapper.builder().build().readTree(in);
            double lowest = file.path("lowestShare").asDouble();
            var models = new HashMap<String, Range>();
            for (var generation : file.path("generations")) {
                long mhz = generation.path("highestMhz").asLong();
                for (var model : generation.path("cores").properties()) {
                    int most = Math.toIntExact(model.getValue().asLong() * 2 * mhz / 1000);
                    models.put(key(model.getKey()), new Range((int) (most * lowest), most));
                }
            }
            return Map.copyOf(models);
        } catch (IOException e) {
            throw new UncheckedIOException("api/gpu-speeds.json isn't in the jar", e);
        }
    }

    /** A model's name as the driver gives it, without what doesn't tell models apart. */
    private static String key(String model) {
        return model.toLowerCase(Locale.ROOT)
                .replace("nvidia", "")
                .replace("geforce", "")
                .replace("with max-q design", "")
                .replace("gpu", "")
                .strip()
                .replaceAll("\\s+", " ");
    }

    /** The most this model can do; empty for one we have no figure for. */
    static OptionalInt most(String model) {
        var range = MODELS.get(key(model));
        return range == null ? OptionalInt.empty() : OptionalInt.of(range.most());
    }

    /** The least this model does; empty for one we have no figure for. */
    static OptionalInt least(String model) {
        var range = MODELS.get(key(model));
        return range == null ? OptionalInt.empty() : OptionalInt.of(range.least());
    }

    /** Why renters shouldn't see it, or null when it's what such a GPU can do. */
    static @Nullable String doubt(String model, int gflops) {
        var range = MODELS.get(key(model));
        if (range == null) {
            return "we have no figure for what this model can do";
        }
        if (gflops > range.most()) {
            return "more than this model can do (at most " + range.most() + ")";
        }
        return gflops < range.least() ? "far less than this model does (at least " + range.least() + ")" : null;
    }

    /** Keeps a measurement of one of the host's GPUs, over the last one; ignored for a GPU it doesn't have. */
    @Transactional
    void measured(UUID hostId, HostAgentReports.GpuSpeed speed) {
        var model = jdbc.sql("""
                        select model from hosts.host_gpus
                        where host_id = :hostId and gpu_uuid = :gpu and gone_at is null
                        """)
                .param("hostId", hostId)
                .param("gpu", speed.gpuUuid())
                .query(String.class)
                .optional();
        if (model.isEmpty()) {
            return;
        }
        var why = doubt(model.get(), speed.gflops());
        jdbc.sql("""
                        insert into hosts.gpu_speeds (host_id, gpu_uuid, gflops, method, seconds, measured_at, state, why)
                        values (:hostId, :gpu, :gflops, :method, :seconds, :now, :state, :why)
                        on conflict (host_id, gpu_uuid) do update
                        set gflops = excluded.gflops, method = excluded.method, seconds = excluded.seconds,
                            measured_at = excluded.measured_at, state = excluded.state, why = excluded.why,
                            decided_by = null, decided_at = null
                        """)
                .param("hostId", hostId)
                .param("gpu", speed.gpuUuid())
                .param("gflops", speed.gflops())
                .param("method", speed.method())
                .param("seconds", speed.seconds())
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("state", why == null ? SHOWN : HELD)
                .param("why", why)
                .update();
    }

    List<Speed> of(UUID hostId) {
        return jdbc.sql("select * from hosts.gpu_speeds where host_id = :hostId order by gpu_uuid")
                .param("hostId", hostId)
                .query((rs, n) -> new Speed(
                        rs.getString("gpu_uuid"),
                        rs.getInt("gflops"),
                        rs.getInt("method"),
                        rs.getInt("seconds"),
                        rs.getTimestamp("measured_at").toInstant(),
                        rs.getString("state"),
                        rs.getString("why")))
                .list();
    }

    /** An admin's word on the host's held speeds: renters see them, or never do. False when none waits. */
    @Transactional
    boolean decide(UUID hostId, boolean show, String reason, AuditTrail.Actor actor) {
        int decided = jdbc.sql("""
                        update hosts.gpu_speeds
                        set state = :state, decided_by = :by, decided_at = :now
                        where host_id = :hostId and state = 'held'
                        """)
                .param("state", show ? SHOWN : HIDDEN)
                .param("by", actor.userId())
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("hostId", hostId)
                .update();
        if (decided == 0) {
            return false;
        }
        jdbc.sql("update hosts.hosts set version = version + 1 where id = :hostId")
                .param("hostId", hostId)
                .update();
        audit.record(new AuditTrail.Entry(
                actor,
                "host.gpu_speed",
                "host",
                hostId.toString(),
                reason,
                Map.of("state", HELD),
                Map.of("state", show ? SHOWN : HIDDEN)));
        return true;
    }

    /** Held speeds, in the host-quality queue; decided on the host's own page, where the figure and the reason are. */
    @Bean
    WorkQueue heldSpeedsQueue() {
        return new WorkQueue() {
            @Override
            public String type() {
                return "host-quality";
            }

            @Override
            public AdminPermission permission() {
                return AdminPermission.HOSTS_READ;
            }

            @Override
            public List<Item> open() {
                return jdbc.sql("""
                                select s.host_id, s.gflops, s.why, s.measured_at from hosts.gpu_speeds s
                                join hosts.hosts h on h.id = s.host_id
                                where s.state = 'held' and h.status <> 'removed'
                                """)
                        .query((rs, n) -> {
                            var host = rs.getObject("host_id", UUID.class);
                            return new WorkQueue.Item(
                                    "gpu-speed-" + host,
                                    "host",
                                    host,
                                    null,
                                    "Host quality: a GPU speed of " + rs.getInt("gflops") + " is "
                                            + rs.getString("why"),
                                    "/admin/hosts/?id=" + host,
                                    "host-quality",
                                    rs.getTimestamp("measured_at").toInstant(),
                                    null,
                                    false,
                                    null,
                                    null,
                                    false);
                        })
                        .list();
            }
        };
    }
}
