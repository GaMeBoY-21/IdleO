package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.hosts.GpuCards;
import com.idleo.controlplane.hosts.SchedulableHosts;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class SchedulableHostService implements SchedulableHosts {

    /**
     * Open to somebody: active, or approved and waiting for its test job; and not stopped by one that failed (ADR 0093).
     */
    private static final String OPEN = """
            (h.status = 'active' or h.status = 'pending' and exists (
                select 1 from hosts.host_checks c where c.host_id = h.id and c.state = 'checking'))
            and not exists (select 1 from hosts.host_checks c where c.host_id = h.id and c.state = 'stopped')""";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Markets markets;

    SchedulableHostService(JdbcClient jdbc, Clock clock, Markets markets) {
        this.markets = markets;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public List<Candidate> listedForBatch() {
        return listed("", null);
    }

    @Override
    public List<Candidate> listedForBatch(Collection<UUID> hostIds) {
        return hostIds.isEmpty() ? List.of() : listed("and h.id in (:ids)", hostIds);
    }

    private List<Candidate> listed(String which, @Nullable Collection<UUID> hostIds) {
        // A country closed to hosting takes no new sessions (ADR 0066); what runs there finishes.
        var open = markets.all().stream()
                .filter(Markets.Market::hosting)
                .map(Markets.Market::country)
                .toList();
        if (open.isEmpty()) {
            return List.of();
        }
        var query = jdbc.sql("""
                        select distinct on (h.id) h.id, h.country, l.price_per_hour, l.currency, h.gpu_temp_cap_c, g.gpu_uuid,
                               g.vram_mb, g.model, g.driver_version, g.cuda_driver_version, h.keep_free_gb,
                               coalesce(h.test_renter_id, k.renter_id) as test_renter_id, h.owner_user_id, h.listing_id, m.cpu_name, m.cpu_cores, m.memory_mb,
                               m.job_memory_mb, m.disk_mb, m.takes_secrets, m.linux_memory_mb, m.disk_limit_gb, m.takes_pieces, t.upload_kbps, t.download_kbps, v.gflops, v.measured_at,
                               sc.sessions_finished + sc.sessions_lost as sessions_known,
                               (h.paused_at is not null and (h.paused_until is null or h.paused_until > :now))
                                   or h.emergency_stopped_at is not null
                                   or (h.maintenance_from <= :now
                                       and (h.maintenance_until is null or h.maintenance_until > :now)) as paused,
                               coalesce(sc.reliability, 0.5) as reliability, coalesce(sc.bandwidth, 0.5) as bandwidth
                        from hosts.hosts h
                        left join hosts.host_scores sc on sc.host_id = h.id
                        left join hosts.host_checks k on k.host_id = h.id
                        left join hosts.machines m on m.host_id = h.id
                        left join hosts.self_tests t on t.host_id = h.id
                        join hosts.price_listings l on l.host_id = h.id and l.workload_type = 'batch'
                        join hosts.host_gpus g on g.host_id = h.id and g.gone_at is null and %s
                        left join hosts.gpu_speeds v
                            on v.host_id = h.id and v.gpu_uuid = g.gpu_uuid and v.state = 'shown'
                        where %s and h.country in (:open) %s
                        order by h.id, g.vram_mb desc, g.gpu_uuid
                        """.formatted(GpuCards.MAY_HOST, OPEN, which))
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("open", open);
        if (hostIds != null) {
            query = query.param("ids", hostIds);
        }
        return query.query((rs, n) -> new Candidate(
                        rs.getObject("id", UUID.class),
                        HourlyPrice.of(rs.getLong("price_per_hour"), rs.getString("currency")),
                        rs.getString("country"),
                        rs.getInt("gpu_temp_cap_c"),
                        rs.getString("gpu_uuid"),
                        rs.getInt("vram_mb"),
                        rs.getString("model"),
                        rs.getInt("keep_free_gb") * 1024,
                        rs.getBoolean("paused"),
                        rs.getDouble("reliability"),
                        rs.getDouble("bandwidth"),
                        rs.getString("driver_version"),
                        rs.getObject("test_renter_id", UUID.class),
                        rs.getObject("owner_user_id", UUID.class),
                        rs.getObject("listing_id", UUID.class),
                        facts(rs)))
                .list();
    }

    private static Facts facts(ResultSet rs) throws SQLException {
        var measuredAt = rs.getTimestamp("measured_at");
        return new Facts(
                rs.getString("cpu_name"),
                rs.getObject("cpu_cores", Integer.class),
                rs.getObject("memory_mb", Integer.class),
                rs.getObject("job_memory_mb", Integer.class),
                rs.getObject("disk_mb", Integer.class),
                rs.getString("cuda_driver_version"),
                rs.getObject("upload_kbps", Integer.class),
                rs.getObject("download_kbps", Integer.class),
                rs.getObject("gflops", Integer.class),
                measuredAt == null ? null : measuredAt.toInstant(),
                HostReliability.label(rs.getDouble("reliability"), rs.getInt("sessions_known"))
                        .name()
                        .toLowerCase(Locale.ROOT),
                rs.getBoolean("takes_secrets"),
                rs.getObject("linux_memory_mb", Integer.class),
                rs.getObject("disk_limit_gb", Integer.class),
                rs.getBoolean("takes_pieces"));
    }

    @Override
    public Optional<UUID> byListing(UUID listingId) {
        return jdbc.sql("select id from hosts.hosts where listing_id = :listing")
                .param("listing", listingId)
                .query(UUID.class)
                .optional();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockForPick(UUID hostId) {
        return jdbc.sql("select h.id from hosts.hosts h where h.id = :hostId and " + OPEN + " for update of h")
                .param("hostId", hostId)
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockForBooking(UUID hostId) {
        return jdbc.sql("select h.id from hosts.hosts h where h.id = :hostId and " + OPEN
                        + " for update of h skip locked")
                .param("hostId", hostId)
                .query(UUID.class)
                .optional()
                .isPresent();
    }
}
