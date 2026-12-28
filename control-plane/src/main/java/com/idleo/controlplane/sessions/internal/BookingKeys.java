package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MoneyText;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CallingKeys;
import com.idleo.controlplane.identity.KeySpending;
import com.idleo.controlplane.sessions.SessionCosts;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The API key each session was booked with, and what a key's sessions cost in a month (ADR 0088). A session counts in the month
 * it was booked, in the account's own time zone: at its spending cap, which no charge ever passes, until it's settled, and then at what it
 * was charged. So a booking that fits in what's left of a key's limit can never take the key past it.
 */
@Component
class BookingKeys implements KeySpending {

    private final JdbcClient jdbc;
    private final ObjectProvider<SessionCosts> costs;
    private final AccountProfiles profiles;
    private final Clock clock;

    BookingKeys(JdbcClient jdbc, ObjectProvider<SessionCosts> costs, AccountProfiles profiles, Clock clock) {
        this.jdbc = jdbc;
        this.costs = costs;
        this.profiles = profiles;
        this.clock = clock;
    }

    /**
     * Refuses with {@code key-limit-reached} a booking that may cost more than the key has left this month. The caller holds the
     * renter's booking lock ({@link SessionLimits#checkNewSession}), so what's left can't change before it commits.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void check(UUID renterId, CallingKeys.CallingKey key, Money maxSpend) {
        var limit = key.perMonth();
        if (limit == null) {
            return;
        }
        var spent = thisMonth(renterId).getOrDefault(key.id(), maxSpend.none());
        if (!limit.currency().equals(maxSpend.currency())) {
            throw ApiProblem.of(
                    Problem.KEY_LIMIT_REACHED,
                    "This API key's monthly limit is in another currency than your account's now. Make a new key.");
        }
        var left = limit.minus(spent).orNone();
        if (maxSpend.isGreaterThan(left)) {
            throw ApiProblem.of(
                    Problem.KEY_LIMIT_REACHED,
                    "This booking may cost up to " + MoneyText.format(maxSpend) + ", and this API key has "
                            + MoneyText.format(left) + " left of its " + MoneyText.format(limit) + " a month.");
        }
    }

    /** Notes the key a session was booked with, in the booking's own transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    void booked(UUID sessionId, UUID keyId) {
        jdbc.sql("update sessions.sessions set api_key_id = :key where id = :id")
                .param("key", keyId)
                .param("id", sessionId)
                .update();
    }

    private record Booked(UUID id, UUID keyId, Money maxSpend, boolean over, boolean ran) {}

    @Override
    public Map<UUID, Money> thisMonth(UUID userId) {
        var zone = profiles.of(userId).zone();
        var from = YearMonth.from(Instant.now(clock).atZone(zone)).atDay(1).atStartOfDay(zone);
        List<Booked> booked = jdbc.sql("""
                        select id, api_key_id, max_spend_paise, currency, state, started_at is not null as ran
                        from sessions.sessions
                        where renter_id = :renter and created_at >= :from and api_key_id is not null
                        """)
                .param("renter", userId)
                .param("from", Timestamp.from(from.toInstant()))
                .query((rs, n) -> new Booked(
                        rs.getObject("id", UUID.class),
                        rs.getObject("api_key_id", UUID.class),
                        Money.of(rs.getLong("max_spend_paise"), rs.getString("currency")),
                        SessionState.valueOf(rs.getString("state")).isFinal,
                        rs.getBoolean("ran")))
                .list();
        var over = booked.stream().filter(Booked::over).map(Booked::id).toList();
        var metered = costs.getIfAvailable();
        Map<UUID, SessionCosts.Cost> cost = metered == null || over.isEmpty() ? Map.of() : metered.of(over);
        var spent = new HashMap<UUID, Money>();
        for (var session : booked) {
            var charged = cost.getOrDefault(session.id(), SessionCosts.Cost.NONE);
            var settled = session.over() && (!session.ran() || charged.closed());
            var counts = settled
                    ? Money.of(charged.chargedPaise(), session.maxSpend().currency())
                    : session.maxSpend();
            spent.merge(session.keyId(), counts, Money::plus);
        }
        return spent;
    }
}
