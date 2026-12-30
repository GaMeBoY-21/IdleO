package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.hosts.HostEmergencyStopped;
import com.idleo.controlplane.hosts.HostRemoved;
import com.idleo.controlplane.hosts.HostStandingChanged;
import com.idleo.controlplane.hosts.HostWork;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What an owner does with a machine after adding it (ADR 0023): rename it, pause and resume it, remove it. Each locks
 * the host's row, so it takes turns with a booking, and each answers empty for a host that isn't the owner's, and
 * fails with {@code host-removed} for one that was removed. The web app and the host's own tray (through {@link
 * HostAgentRequestService}) both call these, and each change tells the agent where the host stands ({@link
 * HostStandingChanged}).
 */
@Service
class HostLifecycle {

    static final Duration LONGEST_PAUSE = Duration.ofDays(7);

    /** How far ahead maintenance may start, and how long one with an end may last (ADR 0107). */
    static final Duration FARTHEST_MAINTENANCE = Duration.ofDays(30);

    /** A start this little in the past is "now": the request took a moment to arrive. */
    private static final Duration JUST_NOW = Duration.ofMinutes(5);

    /**
     * What an owner planned or stopped: when the emergency stop was used, and the maintenance that is still ahead or on;
     * one that has ended counts as none.
     */
    record Planned(
            @Nullable Instant emergencyStoppedAt,
            @Nullable Instant maintenanceFrom,
            @Nullable Instant maintenanceUntil) {

        static final Planned NOTHING = new Planned(null, null, null);
    }

    private final JdbcClient jdbc;
    private final HostRepository hosts;
    private final HostWork work;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;
    private final HostCertificateService certificates;

    HostLifecycle(
            JdbcClient jdbc,
            HostRepository hosts,
            HostWork work,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock,
            HostCertificateService certificates) {
        this.jdbc = jdbc;
        this.hosts = hosts;
        this.work = work;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
        this.certificates = certificates;
    }

    @Transactional
    Optional<Host> rename(UUID owner, UUID hostId, String name) {
        return change(owner, hostId, "name = :name", update -> update.param("name", name));
    }

    /**
     * Stops new offers to the host until {@code until}, or until it's resumed when that's null. A running session
     * finishes.
     */
    @Transactional
    Optional<Host> pause(UUID owner, UUID hostId, @Nullable Instant until) {
        var now = Instant.now(clock);
        if (until != null && !until.isAfter(now)) {
            throw ApiProblem.invalid("until", "must be in the future.");
        }
        if (until != null && until.isAfter(now.plus(LONGEST_PAUSE))) {
            throw ApiProblem.of(Problem.PAUSE_TOO_LONG, "The pause must end within 7 days; it ends " + until + ".");
        }
        return change(
                owner,
                hostId,
                "paused_at = :now, paused_until = :until",
                update -> update.param("now", Timestamp.from(now))
                        .param("until", until == null ? null : Timestamp.from(until), java.sql.Types.TIMESTAMP));
    }

    @Transactional
    Optional<Host> resume(UUID owner, UUID hostId) {
        return change(owner, hostId, "paused_at = null, paused_until = null", update -> update);
    }

    /**
     * The emergency stop (ADR 0107): no new offers until it's turned off, and whatever runs ends now, without saving
     * anything more. It keeps the time it was first used.
     */
    @Transactional
    Optional<Host> emergencyStop(UUID owner, UUID hostId) {
        var now = Instant.now(clock);
        var host = change(
                owner,
                hostId,
                "emergency_stopped_at = coalesce(emergency_stopped_at, :now)",
                update -> update.param("now", Timestamp.from(now)));
        host.ifPresent(stopped -> events.publishEvent(new HostEmergencyStopped(hostId)));
        return host;
    }

    @Transactional
    Optional<Host> endEmergencyStop(UUID owner, UUID hostId) {
        return change(owner, hostId, "emergency_stopped_at = null", update -> update);
    }

    /**
     * No new jobs from {@code from} (now when null) until {@code until}, or until the owner ends it when that's null. A
     * job running when it starts is saved and moves. It replaces any maintenance planned before.
     */
    @Transactional
    Optional<Host> planMaintenance(UUID owner, UUID hostId, @Nullable Instant from, @Nullable Instant until) {
        var now = Instant.now(clock);
        var starts = from == null ? now : from;
        if (starts.isBefore(now.minus(JUST_NOW)) || starts.isAfter(now.plus(FARTHEST_MAINTENANCE))) {
            throw ApiProblem.invalid("from", "must be between now and 30 days from now.");
        }
        if (until != null && (!until.isAfter(starts) || !until.isAfter(now))) {
            throw ApiProblem.invalid("until", "must be after the maintenance starts.");
        }
        if (until != null && until.isAfter(starts.plus(FARTHEST_MAINTENANCE))) {
            throw ApiProblem.invalid("until", "must be within 30 days of the start.");
        }
        return change(
                owner,
                hostId,
                "maintenance_from = :from, maintenance_until = :until",
                update -> update.param("from", Timestamp.from(starts))
                        .param("until", until == null ? null : Timestamp.from(until), java.sql.Types.TIMESTAMP));
    }

    @Transactional
    Optional<Host> endMaintenance(UUID owner, UUID hostId) {
        return change(owner, hostId, "maintenance_from = null, maintenance_until = null", update -> update);
    }

    /** What each host's owner planned or stopped, as of {@code now}. */
    Map<UUID, Planned> planned(Collection<UUID> hostIds, Instant now) {
        var found = new HashMap<UUID, Planned>();
        if (hostIds.isEmpty()) {
            return found;
        }
        jdbc.sql("""
                        select id, emergency_stopped_at, maintenance_from, maintenance_until
                        from hosts.hosts where id in (:hostIds)
                        """).param("hostIds", hostIds).query(rs -> {
            var stopped = rs.getTimestamp("emergency_stopped_at");
            var from = rs.getTimestamp("maintenance_from");
            var until = rs.getTimestamp("maintenance_until");
            boolean over = until != null && !until.toInstant().isAfter(now);
            found.put(
                    rs.getObject("id", UUID.class),
                    new Planned(
                            stopped == null ? null : stopped.toInstant(),
                            from == null || over ? null : from.toInstant(),
                            until == null || over ? null : until.toInstant()));
        });
        return found;
    }

    /**
     * Removes the host for good: refused with {@code host-busy} while it runs a session; otherwise its certificates
     * are revoked, its enrolment code is gone, and {@link HostRemoved} closes its stream. The row stays.
     */
    @Transactional
    Optional<Host> remove(UUID owner, UUID hostId) {
        return remove(owner, hostId, "removed by its owner");
    }

    /** As {@link #remove(UUID, UUID)}, with the reason its history and certificate revocation give. */
    @Transactional
    Optional<Host> remove(UUID owner, UUID hostId, String reason) {
        var host = lock(owner, hostId);
        if (host.isEmpty()) {
            return Optional.empty();
        }
        if (work.isBusy(hostId)) {
            throw ApiProblem.of(Problem.HOST_BUSY, "This host is running a session; remove it when that's over.");
        }
        var now = Timestamp.from(Instant.now(clock));
        jdbc.sql("""
                        update hosts.hosts
                        set status = 'removed', removed_at = :now, paused_at = null, paused_until = null,
                            emergency_stopped_at = null, maintenance_from = null, maintenance_until = null,
                            updated_at = :now, version = version + 1
                        where id = :hostId
                        """).param("now", now).param("hostId", hostId).update();
        certificates.revoke(hostId, reason, AuditTrail.Actor.owner(owner));
        jdbc.sql("delete from hosts.enrolment_codes where host_id = :hostId")
                .param("hostId", hostId)
                .update();
        jdbc.sql("""
                        insert into hosts.status_changes (id, host_id, from_status, to_status, reason, changed_by, created_at)
                        values (:id, :hostId, :from, 'removed', :reason, :by, :now)
                        """)
                .param("id", ids.newId())
                .param("reason", reason)
                .param("hostId", hostId)
                .param("from", host.get().status())
                .param("by", "owner " + owner)
                .param("now", now)
                .update();
        events.publishEvent(new HostRemoved(hostId));
        events.publishEvent(new HostStandingChanged(hostId));
        return hosts.findById(hostId);
    }

    private Optional<Host> change(
            UUID owner, UUID hostId, String set, java.util.function.UnaryOperator<JdbcClient.StatementSpec> params) {
        if (lock(owner, hostId).isEmpty()) {
            return Optional.empty();
        }
        params.apply(jdbc.sql("update hosts.hosts set " + set
                                + ", updated_at = :updatedAt, version = version + 1 where id = :hostId")
                        .param("updatedAt", Timestamp.from(Instant.now(clock)))
                        .param("hostId", hostId))
                .update();
        events.publishEvent(new HostStandingChanged(hostId));
        return hosts.findById(hostId);
    }

    private Optional<Host> lock(UUID owner, UUID hostId) {
        var host = jdbc.sql("select status from hosts.hosts where id = :hostId and owner_user_id = :owner for update")
                .param("hostId", hostId)
                .param("owner", owner)
                .query(String.class)
                .optional();
        if (host.isPresent() && HostStatus.REMOVED.dbValue().equals(host.get())) {
            throw ApiProblem.of(Problem.HOST_REMOVED, "This host was removed.");
        }
        return host.flatMap(status -> hosts.findById(hostId));
    }
}
