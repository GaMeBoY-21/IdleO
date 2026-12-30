package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.sessions.MeteredSessions;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class MeteredSessionService implements MeteredSessions {

    private final SessionStore store;
    private final LeaseBook leases;
    private final LeaseProperties leaseProperties;
    private final JdbcClient jdbc;
    private final Checkpoints checkpoints;
    private final TemplateCatalog catalog;

    MeteredSessionService(
            SessionStore store,
            LeaseBook leases,
            LeaseProperties leaseProperties,
            JdbcClient jdbc,
            Checkpoints checkpoints,
            TemplateCatalog catalog) {
        this.store = store;
        this.leases = leases;
        this.leaseProperties = leaseProperties;
        this.jdbc = jdbc;
        this.checkpoints = checkpoints;
        this.catalog = catalog;
    }

    @Override
    public java.util.Map<UUID, String> serviceNames(java.util.Collection<UUID> sessionIds) {
        var names = new java.util.HashMap<UUID, String>();
        for (var sessionId : sessionIds) {
            store.find(sessionId)
                    .flatMap(session -> catalog.serviceOf(session.templateId()))
                    .ifPresent(service -> names.put(sessionId, service.name()));
        }
        return names;
    }

    @Override
    public Optional<Instant> lastCompleteCheckpointAt(UUID sessionId, int attempt) {
        return checkpoints.newest(sessionId, attempt).map(Checkpoints.Complete::completedAt);
    }

    @Override
    public Duration leaseTtl() {
        return leaseProperties.ttl();
    }

    @Override
    public Optional<Session> session(UUID sessionId) {
        return store.find(sessionId)
                .map(session -> new Session(
                        session.id(),
                        session.renterId(),
                        session.maxSpend(),
                        session.startedAt(),
                        session.attempt(),
                        session.hostId(),
                        !session.state().isFinal));
    }

    @Override
    public List<Attempt> attempts(UUID sessionId) {
        return jdbc.sql("""
                        select a.attempt, a.host_id, a.price_per_hour, a.currency, a.host_price_per_hour, a.host_currency,
                               a.fx_quote_id, a.minute_index_base, a.start_delivered_at,
                               a.running_at, a.ended_at
                        from sessions.attempts a
                        where a.session_id = :sessionId
                        order by a.attempt
                        """)
                .param("sessionId", sessionId)
                .query(MeteredSessionService::attempt)
                .list();
    }

    @Override
    public List<UUID> ranOn(Collection<UUID> hostIds, Instant since) {
        return hostIds.isEmpty()
                ? List.of()
                : jdbc.sql("""
                                select distinct session_id from sessions.attempts
                                where host_id in (:hostIds) and (ended_at is null or ended_at >= :since)
                                """)
                        .param("hostIds", hostIds)
                        .param("since", Timestamp.from(since))
                        .query(UUID.class)
                        .list();
    }

    @Override
    public Map<UUID, Map<Integer, UUID>> hostsByAttempt(Collection<UUID> sessionIds) {
        var hosts = new HashMap<UUID, Map<Integer, UUID>>();
        if (!sessionIds.isEmpty()) {
            jdbc.sql("""
                            select session_id, attempt, host_id from sessions.attempts where session_id in (:sessionIds)
                            """).param("sessionIds", sessionIds).query(rs -> {
                hosts.computeIfAbsent(rs.getObject("session_id", UUID.class), id -> new HashMap<>())
                        .put(rs.getInt("attempt"), rs.getObject("host_id", UUID.class));
            });
        }
        return hosts;
    }

    @Override
    public Map<UUID, Map<Integer, HourlyPrice>> prices(Collection<UUID> sessionIds) {
        var prices = new HashMap<UUID, Map<Integer, HourlyPrice>>();
        if (!sessionIds.isEmpty()) {
            jdbc.sql("""
                            select session_id, attempt, price_per_hour, currency from sessions.attempts
                            where session_id in (:sessionIds)
                            """).param("sessionIds", sessionIds).query(rs -> {
                prices.computeIfAbsent(rs.getObject("session_id", UUID.class), id -> new HashMap<>())
                        .put(
                                rs.getInt("attempt"),
                                HourlyPrice.of(rs.getLong("price_per_hour"), rs.getString("currency")));
            });
        }
        return prices;
    }

    @Override
    public boolean leaseCovered(UUID sessionId, int attempt, Instant from, Instant until) {
        return leases.covered(sessionId, attempt, from, until);
    }

    private static Attempt attempt(ResultSet rs, int row) throws SQLException {
        return new Attempt(
                rs.getInt("attempt"),
                rs.getObject("host_id", UUID.class),
                java.util.Objects.requireNonNull(SessionStore.price(rs)),
                java.util.Objects.requireNonNull(SessionStore.hostPrice(rs)),
                rs.getObject("fx_quote_id", UUID.class),
                rs.getInt("minute_index_base"),
                instant(rs.getTimestamp("start_delivered_at")),
                instant(rs.getTimestamp("running_at")),
                instant(rs.getTimestamp("ended_at")));
    }

    private static @Nullable Instant instant(@Nullable Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
