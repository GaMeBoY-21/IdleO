package com.idleo.controlplane.metering.internal;

import com.idleo.controlplane.Paise;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionRefunds;
import com.idleo.controlplane.sessions.MeteredSessions;
import com.idleo.controlplane.sessions.SessionCosts;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What a session has cost so far (ADR 0017): charged, accrued, whether its credit is low, and whether it's closed.
 * Charged is net of everything given back: lost time, and refunds for reports (ADR 0028). The spending cap counts
 * charges before report refunds ({@link Settlements#chargedNet}), so a refund never lets a session be charged more.
 * Both are what the renter pays, GST and all once it's charged (ADR 0039).
 */
@Component
class Costs implements SessionCosts {

    private final MeteredSessions sessions;
    private final Settlements settlements;
    private final SessionRefunds refunds;
    private final JdbcClient jdbc;
    private final CreditReservations reservations;

    Costs(
            MeteredSessions sessions,
            Settlements settlements,
            SessionRefunds refunds,
            JdbcClient jdbc,
            CreditReservations reservations) {
        this.reservations = reservations;
        this.sessions = sessions;
        this.settlements = settlements;
        this.refunds = refunds;
        this.jdbc = jdbc;
    }

    @Override
    public Map<UUID, Cost> of(Collection<UUID> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        record Row(boolean lowCredit, boolean closed) {}
        var rows = new HashMap<UUID, Row>();
        jdbc.sql("""
                        select session_id, low_credit, closed_at is not null as closed from metering.metered_sessions
                        where session_id in (:sessionIds)
                        """).param("sessionIds", sessionIds).query(rs -> {
            rows.put(
                    rs.getObject("session_id", UUID.class),
                    new Row(rs.getBoolean("low_credit"), rs.getBoolean("closed")));
        });
        var charged = settlements.chargedNet(sessionIds);
        var refunded = refunds.refunded(sessionIds);
        var accrued = accruedPaise(sessionIds);
        var costs = new HashMap<UUID, Cost>();
        for (var sessionId : sessionIds) {
            var row = rows.getOrDefault(sessionId, new Row(false, false));
            costs.put(
                    sessionId,
                    new Cost(
                            charged.getOrDefault(sessionId, Paise.ZERO)
                                    .minus(refunded.getOrDefault(sessionId, Paise.ZERO))
                                    .value(),
                            reservations
                                    .renterCost(Paise.of(accrued.getOrDefault(sessionId, 0L)))
                                    .value(),
                            row.lowCredit(),
                            row.closed()));
        }
        return costs;
    }

    /** What both witnesses saw that isn't settled yet, at each minute's attempt's price (before GST). */
    long accruedPaise(UUID sessionId) {
        return accruedPaise(List.of(sessionId)).getOrDefault(sessionId, 0L);
    }

    private Map<UUID, Long> accruedPaise(Collection<UUID> sessionIds) {
        record Minutes(UUID sessionId, int attempt, long count) {}
        var unsettled = jdbc.sql("""
                        select session_id, agent_attempt, count(*) as minutes from metering.usage_minutes
                        where session_id in (:sessionIds) and agent_reported and lease_alive
                          and agent_attempt = lease_attempt and not billed and not waived
                        group by session_id, agent_attempt
                        """)
                .param("sessionIds", sessionIds)
                .query((rs, n) -> new Minutes(
                        rs.getObject("session_id", UUID.class), rs.getInt("agent_attempt"), rs.getLong("minutes")))
                .list();
        var prices = sessions.prices(unsettled.stream().map(Minutes::sessionId).collect(Collectors.toSet()));
        var accrued = new HashMap<UUID, Long>();
        for (var minutes : unsettled) {
            long price = prices.getOrDefault(minutes.sessionId(), Map.of()).getOrDefault(minutes.attempt(), 0);
            accrued.merge(minutes.sessionId(), Math.multiplyExact(price, minutes.count()), Math::addExact);
        }
        return accrued;
    }
}
