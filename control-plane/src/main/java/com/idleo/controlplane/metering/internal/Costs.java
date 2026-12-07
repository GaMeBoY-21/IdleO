package com.idleo.controlplane.metering.internal;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionRefunds;
import com.idleo.controlplane.sessions.MeteredSessions;
import com.idleo.controlplane.sessions.SessionCosts;
import java.util.Collection;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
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
        record Row(boolean lowCredit, boolean closed, long paidAhead) {}
        var rows = new HashMap<UUID, Row>();
        jdbc.sql("""
                        select session_id, low_credit, closed_at is not null as closed, paid_ahead
                        from metering.metered_sessions
                        where session_id in (:sessionIds)
                        """).param("sessionIds", sessionIds).query(rs -> {
            rows.put(
                    rs.getObject("session_id", UUID.class),
                    new Row(rs.getBoolean("low_credit"), rs.getBoolean("closed"), rs.getLong("paid_ahead")));
        });
        var charged = settlements.chargedNet(sessionIds);
        var refunded = refunds.refunded(sessionIds);
        var accrued = accrued(sessionIds);
        var costs = new HashMap<UUID, Cost>();
        for (var sessionId : sessionIds) {
            var row = rows.getOrDefault(sessionId, new Row(false, false, 0));
            costs.put(
                    sessionId,
                    new Cost(
                            minor(charged.get(sessionId)) - minor(refunded.get(sessionId)),
                            accrued.containsKey(sessionId)
                                    ? reservations
                                            .renterCost(HourlyPrice.roundUp(
                                                    accrued.get(sessionId).sixtieths() - row.paidAhead(),
                                                    accrued.get(sessionId).currency()))
                                            .minorUnits()
                                    : 0,
                            row.lowCredit(),
                            row.closed()));
        }
        return costs;
    }

    private static long minor(@Nullable Money money) {
        return money == null ? 0 : money.minorUnits();
    }

    /** Minutes not settled yet, at their attempts' prices, in sixtieths of a minor unit (before GST). */
    private record Accrued(long sixtieths, Currency currency) {}

    /** What both witnesses saw that isn't settled yet, in sixtieths of a minor unit, before what's paid ahead. */
    long accruedSixtieths(UUID sessionId) {
        var accrued = accrued(List.of(sessionId)).get(sessionId);
        return accrued == null ? 0 : accrued.sixtieths();
    }

    private Map<UUID, Accrued> accrued(Collection<UUID> sessionIds) {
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
        var accrued = new HashMap<UUID, Accrued>();
        for (var minutes : unsettled) {
            var price = prices.getOrDefault(minutes.sessionId(), Map.of()).get(minutes.attempt());
            if (price != null) {
                accrued.merge(
                        minutes.sessionId(),
                        new Accrued(price.sixtieths(minutes.count()), price.currency()),
                        (one, other) -> new Accrued(Math.addExact(one.sixtieths(), other.sixtieths()), one.currency()));
            }
        }
        return accrued;
    }
}
