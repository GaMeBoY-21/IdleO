package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.SemanticVersion;
import com.idleo.controlplane.hosts.AgentReleaseCached;
import com.idleo.controlplane.hosts.AgentVersions;
import java.time.Duration;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The one judge of the app's versions (ADR 0094). The marks and the releases are read at most every few seconds, since
 * every heartbeat asks; a change made on this instance is seen at once.
 */
@Component
class AgentVersionPolicy implements AgentVersions {

    /** The releases the control plane supports, the newest that reached every laptop among them (architecture rule 8). */
    static final int SUPPORTED_RELEASES = 3;

    private static final long MAX_AGE_NANOS = Duration.ofSeconds(10).toNanos();

    record Mark(String version, State state, String message) {}

    /**
     * @param full the releases that reached every laptop, newest first
     */
    record Known(Map<String, Mark> marks, List<SemanticVersion> full, long readAt) {}

    private final JdbcClient jdbc;
    private final SemanticVersion minimum;
    private volatile @Nullable Known known;

    AgentVersionPolicy(JdbcClient jdbc, @Value("${agentgateway.minimum-agent-version}") String minimum) {
        this.jdbc = jdbc;
        this.minimum = SemanticVersion.parse(minimum)
                .orElseThrow(() -> new IllegalStateException("agentgateway.minimum-agent-version is not semver"));
    }

    @Override
    public Standing of(String version) {
        return judge(minimum, known(), version);
    }

    static Standing judge(SemanticVersion minimum, Known now, String version) {
        var mark = now.marks().get(version);
        if (mark != null) {
            return new Standing(mark.state(), mark.message());
        }
        var running = SemanticVersion.parse(version).orElse(null);
        if (running == null || running.compareTo(minimum) < 0) {
            return new Standing(State.MUST_UPDATE, null);
        }
        var full = now.full();
        if (full.isEmpty() || running.compareTo(full.getFirst()) >= 0) {
            return new Standing(State.CURRENT, null);
        }
        boolean older = full.size() >= SUPPORTED_RELEASES && running.compareTo(full.get(SUPPORTED_RELEASES - 1)) < 0;
        return new Standing(older ? State.MUST_UPDATE : State.SUPPORTED, null);
    }

    @Override
    public Optional<Standing> ofHost(UUID hostId) {
        return jdbc.sql("select agent_version from hosts.hosts where id = :id and agent_version is not null")
                .param("id", hostId)
                .query(String.class)
                .optional()
                .map(this::of);
    }

    @Override
    public Set<UUID> blockedAmong(Collection<UUID> hostIds) {
        var blocked = known().marks().values().stream()
                .filter(mark -> mark.state() == State.BLOCKED)
                .map(Mark::version)
                .toList();
        if (blocked.isEmpty() || hostIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("select id from hosts.hosts where id in (:ids) and agent_version in (:versions)")
                .param("ids", hostIds)
                .param("versions", blocked)
                .query(UUID.class)
                .list());
    }

    /** A mark changed, or a release reached more laptops: read again at the next question. */
    void forget() {
        known = null;
    }

    @EventListener
    void on(AgentReleaseCached event) {
        forget();
    }

    private Known known() {
        var held = known;
        if (held != null && System.nanoTime() - held.readAt() < MAX_AGE_NANOS) {
            return held;
        }
        var marks = jdbc
                .sql("select release, mark, host_message from hosts.agent_versions where mark <> 'none'")
                .query((rs, n) -> new Mark(
                        rs.getString("release"),
                        "blocked".equals(rs.getString("mark")) ? State.BLOCKED : State.MUST_UPDATE,
                        rs.getString("host_message")))
                .list()
                .stream()
                .collect(Collectors.toMap(Mark::version, mark -> mark));
        var full =
                jdbc
                        .sql("select release from hosts.agent_rollouts where percent = 100")
                        .query(String.class)
                        .list()
                        .stream()
                        .map(release -> SemanticVersion.parse(release).orElse(null))
                        .filter(Objects::nonNull)
                        .sorted(Comparator.<SemanticVersion>naturalOrder().reversed())
                        .toList();
        var read = new Known(marks, full, System.nanoTime());
        known = read;
        return read;
    }
}
