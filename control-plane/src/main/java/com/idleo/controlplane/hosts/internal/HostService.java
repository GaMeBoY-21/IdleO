package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.SanctionsScreening;
import com.idleo.controlplane.hosts.GpuCards;
import com.idleo.controlplane.hosts.HostGpus;
import com.idleo.controlplane.hosts.HostOwners;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Hosts and their enrolment codes, always scoped to the owner. */
@Service
class HostService implements HostOwners, HostGpus {

    static final Duration CODE_LIFETIME = Duration.ofHours(1);

    private final HostRepository hosts;
    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final Clock clock;
    private final AccountProfiles profiles;
    private final Markets markets;
    private final SanctionsScreening sanctions;
    private final SecureRandom random = new SecureRandom();

    HostService(
            HostRepository hosts,
            JdbcClient jdbc,
            IdGenerator ids,
            Clock clock,
            AccountProfiles profiles,
            Markets markets,
            SanctionsScreening sanctions) {
        this.profiles = profiles;
        this.markets = markets;
        this.sanctions = sanctions;
        this.hosts = hosts;
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
    }

    record IssuedCode(String code, Instant expiresAt) {}

    /** A GPU the host's agent reported; gone once a later Hello left it out. */
    record ReportedGpu(String model, int vramMb, boolean gone) {}

    /**
     * A new machine of the owner's: refused where hosting isn't open (ADR 0066), and while a name of theirs waits for an admin
     * against a sanctions list.
     */
    Host create(UUID ownerUserId, String name) {
        markets.requireHosting(profiles.of(ownerUserId).country());
        if (sanctions.held(ownerUserId)) {
            throw ApiProblem.of(
                    Problem.ACCOUNT_UNDER_REVIEW,
                    "We're checking something about your account before you add a laptop.");
        }
        return hosts.save(Host.newHost(ids.newId(), ownerUserId, name, Instant.now(clock)));
    }

    @Override
    public boolean owns(UUID userId, UUID hostId) {
        return find(userId, hostId).isPresent();
    }

    @Override
    public Map<UUID, Map<String, Gpu>> reportedBy(Collection<UUID> hostIds) {
        var gpus = new HashMap<UUID, Map<String, Gpu>>();
        if (!hostIds.isEmpty()) {
            jdbc.sql("select host_id, gpu_uuid, model, vram_mb from hosts.host_gpus where host_id in (:hostIds)")
                    .param("hostIds", hostIds)
                    .query(rs -> {
                        gpus.computeIfAbsent(rs.getObject("host_id", UUID.class), id -> new HashMap<>())
                                .put(rs.getString("gpu_uuid"), new Gpu(rs.getString("model"), rs.getInt("vram_mb")));
                    });
        }
        return gpus;
    }

    @Override
    public Optional<String> driverVersion(UUID hostId, String gpuUuid) {
        return jdbc.sql("select driver_version from hosts.host_gpus where host_id = :hostId and gpu_uuid = :uuid"
                        + " and driver_version is not null")
                .param("hostId", hostId)
                .param("uuid", gpuUuid)
                .query(String.class)
                .optional();
    }

    /** The owner's host, removed or not: the ledger still points at a removed one. */
    @Override
    public Optional<Gpu> largest(UUID hostId) {
        return jdbc.sql("""
                        select g.model, g.vram_mb from hosts.host_gpus g
                        where g.host_id = :hostId and g.gone_at is null and %s
                        order by g.vram_mb desc, g.gpu_uuid limit 1
                        """.formatted(GpuCards.MAY_HOST))
                .param("hostId", hostId)
                .query((rs, n) -> new Gpu(rs.getString("model"), rs.getInt("vram_mb")))
                .optional();
    }

    Optional<Host> find(UUID ownerUserId, UUID hostId) {
        return hosts.findByIdAndOwnerUserId(hostId, ownerUserId);
    }

    @Override
    public Optional<UUID> ownerOf(UUID hostId) {
        return hosts.findById(hostId).map(Host::ownerUserId);
    }

    @Override
    public List<OwnedHost> ownedBy(UUID userId) {
        return hosts.findAllByOwnerUserIdOrderByCreatedAt(userId).stream()
                .map(host -> new OwnedHost(host.id(), host.name(), host.removed()))
                .toList();
    }

    @Override
    public java.util.Map<UUID, UUID> ownersOf(java.util.Collection<UUID> hostIds) {
        var owners = new java.util.HashMap<UUID, UUID>();
        if (!hostIds.isEmpty()) {
            jdbc.sql("select id, owner_user_id from hosts.hosts where id = any(cast(:ids as uuid[]))")
                    // One array, not a parameter each: a fleet has more hosts than a statement may have parameters.
                    .param(
                            "ids",
                            hostIds.stream()
                                    .map(UUID::toString)
                                    .collect(java.util.stream.Collectors.joining(",", "{", "}")))
                    .query(rs -> {
                        owners.put(rs.getObject("id", UUID.class), rs.getObject("owner_user_id", UUID.class));
                    });
        }
        return owners;
    }

    @Override
    public List<UUID> ownersRunning(
            @org.jspecify.annotations.Nullable String minAgentVersion,
            @org.jspecify.annotations.Nullable String maxAgentVersion) {
        var min = minAgentVersion == null
                ? null
                : com.idleo.controlplane.SemanticVersion.parse(minAgentVersion).orElse(null);
        var max = maxAgentVersion == null
                ? null
                : com.idleo.controlplane.SemanticVersion.parse(maxAgentVersion).orElse(null);
        var owners = new java.util.LinkedHashSet<UUID>();
        jdbc.sql("select owner_user_id, agent_version from hosts.hosts where status <> 'removed' order by created_at")
                .query(rs -> {
                    var owner = rs.getObject("owner_user_id", UUID.class);
                    if (min == null && max == null) {
                        owners.add(owner);
                        return;
                    }
                    var version = rs.getString("agent_version");
                    var parsed = version == null
                            ? null
                            : com.idleo.controlplane.SemanticVersion.parse(version)
                                    .orElse(null);
                    if (parsed != null
                            && (min == null || parsed.compareTo(min) >= 0)
                            && (max == null || parsed.compareTo(max) <= 0)) {
                        owners.add(owner);
                    }
                });
        return List.copyOf(owners);
    }

    /** The owner's hosts, not the ones they removed. */
    List<Host> list(UUID ownerUserId) {
        return hosts.findAllByOwnerUserIdAndRemovedAtIsNullOrderByCreatedAt(ownerUserId);
    }

    /** The GPUs each of these hosts reported, in the order they were first seen. */
    Map<UUID, List<ReportedGpu>> gpus(Collection<UUID> hostIds) {
        if (hostIds.isEmpty()) {
            return Map.of();
        }
        var gpus = new HashMap<UUID, List<ReportedGpu>>();
        jdbc.sql("""
                        select host_id, model, vram_mb, gone_at from hosts.host_gpus
                        where host_id in (:hostIds)
                        order by first_seen_at, gpu_uuid
                        """).param("hostIds", hostIds).query(rs -> {
            gpus.computeIfAbsent(rs.getObject("host_id", UUID.class), id -> new ArrayList<>())
                    .add(new ReportedGpu(
                            rs.getString("model"), rs.getInt("vram_mb"), rs.getTimestamp("gone_at") != null));
        });
        return gpus;
    }

    /**
     * What a host's latest self-test found out about the laptop, for its machine page.
     *
     * @param uploadCapKbps the most a job may upload at once on it, in kbit/s (ADR 0038), from its latest speed check; empty
     *     until it has measured its upload
     * @param otherLinuxApps how many other Linux distributions share one kernel with ours (ADR 0081)
     */
    record Found(@Nullable Integer uploadCapKbps, @Nullable Integer otherLinuxApps) {
        static final Found NOTHING = new Found(null, null);
    }

    /** What each of these hosts' latest self-test found; a host that has run none isn't in the map. */
    Map<UUID, Found> found(Collection<UUID> hostIds) {
        if (hostIds.isEmpty()) {
            return Map.of();
        }
        var found = new HashMap<UUID, Found>();
        jdbc.sql("select host_id, upload_cap_kbps, other_linux_apps from hosts.self_tests where host_id in (:hostIds)")
                .param("hostIds", hostIds)
                .query(rs -> {
                    found.put(
                            rs.getObject("host_id", UUID.class),
                            new Found(
                                    rs.getObject("upload_cap_kbps", Integer.class),
                                    rs.getObject("other_linux_apps", Integer.class)));
                });
        return found;
    }

    /** Those of these hosts a failed test job keeps from new jobs until an admin decides (ADR 0093). */
    Set<UUID> stopped(Collection<UUID> hostIds) {
        return hostIds.isEmpty()
                ? Set.of()
                : new HashSet<>(jdbc.sql(
                                "select host_id from hosts.host_checks where host_id in (:hostIds) and state = 'stopped'")
                        .param("hostIds", hostIds)
                        .query(UUID.class)
                        .list());
    }

    /** A new one-time code for the host, replacing any earlier one; empty if it isn't the owner's. */
    @Transactional
    Optional<IssuedCode> issueCode(UUID ownerUserId, UUID hostId) {
        if (find(ownerUserId, hostId).isEmpty()) {
            return Optional.empty();
        }
        var now = Instant.now(clock);
        var code = EnrolmentCodes.generate(random);
        var expiresAt = now.plus(CODE_LIFETIME);
        jdbc.sql("""
                        insert into hosts.enrolment_codes (host_id, code_hash, expires_at, created_at, used_at)
                        values (:hostId, :hash, :expiresAt, :now, null)
                        on conflict (host_id) do update
                        set code_hash = excluded.code_hash, expires_at = excluded.expires_at,
                            created_at = excluded.created_at, used_at = null
                        """)
                .param("hostId", hostId)
                .param(
                        "hash",
                        EnrolmentCodes.hash(EnrolmentCodes.normalise(code).orElseThrow()))
                .param("expiresAt", Timestamp.from(expiresAt))
                .param("now", Timestamp.from(now))
                .update();
        return Optional.of(new IssuedCode(code, expiresAt));
    }
}
