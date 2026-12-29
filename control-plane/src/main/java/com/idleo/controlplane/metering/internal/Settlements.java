package com.idleo.controlplane.metering.internal;

import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MoneyText;
import com.idleo.controlplane.billing.CreditReservations;
import com.idleo.controlplane.billing.SessionCharges;
import com.idleo.controlplane.sessions.MeteredSessions;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Settles a session's billable minutes. One settlement,
 * in one transaction under the session's row lock: claim the billable, unbilled, unwaived minutes before the
 * window's end, charge them as one ledger transaction, and move the hold. Its {@code txn_id} is a name-based UUID
 * of the session and the window's number, so a retry after a crash, which rolled everything back, settles the same
 * window under the same id, and a window already settled claims nothing.
 *
 * <p>A minute is claimed only while the session can pay for it: never past its spending cap, and never past its
 * hold plus the renter's available balance. Minutes beyond either are left unbilled and go to review.
 */
@Component
class Settlements {

    private static final Logger log = LoggerFactory.getLogger(Settlements.class);

    /** A hold covers this many minutes ahead. */
    static final int HOLD_MINUTES = CreditReservations.HOLD_MINUTES;

    private final MeteredSessions sessions;
    private final SessionCharges charges;
    private final CreditReservations reservations;
    private final JdbcClient jdbc;

    Settlements(MeteredSessions sessions, SessionCharges charges, CreditReservations reservations, JdbcClient jdbc) {
        this.sessions = sessions;
        this.charges = charges;
        this.reservations = reservations;
        this.jdbc = jdbc;
    }

    /**
     * The metered session, as a settlement needs it.
     *
     * @param paidAhead what rounding earlier charges up has already paid for, in sixtieths of a minor unit (ADR 0066)
     */
    record Metered(UUID sessionId, UUID renterId, Money maxSpend, int settlements, long paidAhead) {

        static final String SELECT = """
                select session_id, renter_id, max_spend_paise, currency, settlements, paid_ahead
                from metering.metered_sessions where session_id = :sessionId""";

        static Metered of(ResultSet rs, int row) throws SQLException {
            return new Metered(
                    rs.getObject("session_id", UUID.class),
                    rs.getObject("renter_id", UUID.class),
                    Money.of(rs.getLong("max_spend_paise"), rs.getString("currency")),
                    rs.getInt("settlements"),
                    rs.getLong("paid_ahead"));
        }

        /** What {@code sixtieths} of a minor unit of minutes cost, once what's paid ahead is taken off: rounded up. */
        Money cost(long sixtieths) {
            return HourlyPrice.roundUp(sixtieths - paidAhead, maxSpend.currency());
        }
    }

    /** One host's minutes in a settlement: what they cost the renter and are worth to the host, in sixtieths. */
    private record HostMinutes(MeteredSessions.Attempt attempt, int minutes, long cost, long worth) {

        static HostMinutes one(MeteredSessions.Attempt attempt) {
            return new HostMinutes(
                    attempt,
                    1,
                    attempt.price().sixtieths(1),
                    attempt.hostPrice().sixtieths(1));
        }

        HostMinutes plus(HostMinutes other) {
            return new HostMinutes(other.attempt, minutes + other.minutes, cost + other.cost, worth + other.worth);
        }
    }

    /** A billable minute: the attempt that ran it decides its price and host. */
    private record Minute(int index, Instant minuteAt, int attempt) {}

    /** The ledger transaction of a session's n-th settlement. */
    static UUID txnId(UUID sessionId, int windowNumber) {
        return UUID.nameUUIDFromBytes(
                ("session-settlement:" + sessionId + ":" + windowNumber).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Settles the session's billable minutes before {@code windowEnd} (all of them when null). Returns what it
     * charged, zero if there was nothing to charge. The caller holds the session's row lock.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    Money settle(Metered session, @Nullable Instant windowEnd, Instant now) {
        var attempts = new HashMap<Integer, MeteredSessions.Attempt>();
        for (var attempt : sessions.attempts(session.sessionId())) {
            attempts.put(attempt.attempt(), attempt);
        }
        var limit = limit(session);
        var claimed = new ArrayList<Minute>();
        var parts = new LinkedHashMap<UUID, HostMinutes>();
        long total = 0;
        for (var minute : billable(session.sessionId(), windowEnd)) {
            var attempt = attempts.get(minute.attempt());
            if (attempt == null) {
                continue;
            }
            long next = Math.addExact(total, attempt.price().sixtieths(1));
            // The limit is in what the renter pays, GST and all (ADR 0039).
            if (reservations.renterCost(session.cost(next)).isGreaterThan(limit)) {
                break;
            }
            total = next;
            parts.merge(attempt.hostId(), HostMinutes.one(attempt), HostMinutes::plus);
            claimed.add(minute);
        }
        if (claimed.isEmpty()) {
            return session.maxSpend().none();
        }
        var charged = post(session, attempts, claimed, parts, windowEnd, now, true);
        log.info(
                "Settled session {} window {}: {} minutes, {} ({} to hosts, {} commission)",
                session.sessionId(),
                session.settlements() + 1,
                claimed.size(),
                charged.amount(),
                charged.hostShare().minorUnits(),
                charged.commission().minorUnits());
        return charged.amount();
    }

    /**
     * Charges one minute from the review queue that an admin decided was worked (ADR 0027), as a settlement of its
     * own: the session's next window number, one ledger transaction, at the price of the attempt that ran it. Refused,
     * charging nothing, past the session's spending cap or what the renter's credit can pay. The caller holds the
     * session's row lock; the minute isn't marked billed, since one witness never saw it.
     *
     * @return the settlement's ledger transaction
     */
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = NotChargeable.class)
    UUID settleReviewed(Metered session, int minuteIndex, Instant minuteAt, int attempt, Instant now) {
        var attempts = new HashMap<Integer, MeteredSessions.Attempt>();
        for (var known : sessions.attempts(session.sessionId())) {
            attempts.put(known.attempt(), known);
        }
        var ran = java.util.Optional.ofNullable(attempts.get(attempt))
                .orElseThrow(() -> new NotChargeable(
                        "attempt " + attempt + " of the session isn't known, so there's no price or host to charge"));
        var cost = session.cost(ran.price().sixtieths(1));
        var limit = limit(session);
        if (reservations.renterCost(cost).isGreaterThan(limit)) {
            throw new NotChargeable(
                    "the minute costs " + MoneyText.format(cost) + ", but the session's spending cap and"
                            + " the renter's credit leave only " + MoneyText.format(limit));
        }
        post(
                session,
                attempts,
                List.of(new Minute(minuteIndex, minuteAt, attempt)),
                Map.of(ran.hostId(), HostMinutes.one(ran)),
                null,
                now,
                false);
        return txnId(session.sessionId(), session.settlements() + 1);
    }

    /** The reviewed minute can't be charged; nothing changed. */
    static final class NotChargeable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NotChargeable(String message) {
            super(message);
        }
    }

    /**
     * Posts a settlement of {@code claimed}: marks them billed if {@code markBilled}, charges them as one ledger
     * transaction, and records it and each host's part, as the session's next window.
     */
    private SessionCharges.Charged post(
            Metered session,
            Map<Integer, MeteredSessions.Attempt> attempts,
            List<Minute> claimed,
            Map<UUID, HostMinutes> parts,
            @Nullable Instant windowEnd,
            Instant now,
            boolean markBilled) {
        int number = session.settlements() + 1;
        var txnId = txnId(session.sessionId(), number);
        if (markBilled) {
            for (var minute : claimed) {
                jdbc.sql("""
                                update metering.usage_minutes set billed = true, settlement_txn = :txnId
                                where session_id = :sessionId and minute_index = :index and minute_at = :minuteAt
                                  and not billed and not waived
                                """)
                        .param("txnId", txnId)
                        .param("sessionId", session.sessionId())
                        .param("index", minute.index())
                        .param("minuteAt", Timestamp.from(minute.minuteAt()))
                        .update();
            }
        }
        // Each host's minutes in turn, rounded up, less what rounding has paid for already.
        long paidAhead = session.paidAhead();
        var total = session.maxSpend().none();
        var asked = new ArrayList<SessionCharges.Part>();
        for (var part : parts.values()) {
            long due = part.cost() - paidAhead;
            var amount = HourlyPrice.roundUp(due, session.maxSpend().currency());
            paidAhead = amount.minorUnits() * 60 - due;
            total = total.plus(amount);
            asked.add(new SessionCharges.Part(
                    part.attempt().hostId(),
                    amount,
                    part.worth(),
                    part.attempt().hostPrice().currency(),
                    part.attempt().quoteId(),
                    carried(session.sessionId(), part.attempt().hostId())));
        }
        var chargedBefore = chargedNet(session);
        var charged = charges.settle(new SessionCharges.Charge(
                session.sessionId(),
                session.renterId(),
                txnId,
                asked,
                holdTarget(session, attempts, chargedBefore.plus(total))));
        var margin =
                charged.hosts().stream().map(SessionCharges.HostShare::margin).reduce(total.none(), Money::plus);
        jdbc.sql("""
                        insert into metering.settlements
                            (txn_id, session_id, window_number, window_end, minutes, amount_paise, host_share_paise,
                             commission_paise, fx_margin_paise, currency, settled_at)
                        values (:txnId, :sessionId, :number, :windowEnd, :minutes, :amount, :hostShare, :commission,
                                :margin, :currency, :now)
                        """)
                .param("txnId", txnId)
                .param("sessionId", session.sessionId())
                .param("number", number)
                .param("windowEnd", windowEnd == null ? null : Timestamp.from(windowEnd))
                .param("minutes", claimed.size())
                .param("amount", charged.amount().minorUnits())
                .param("hostShare", charged.hostShare().minorUnits())
                .param("commission", charged.commission().minorUnits())
                .param("margin", margin.minorUnits())
                .param("currency", total.currencyCode())
                .param("now", Timestamp.from(now))
                .update();
        for (var host : charged.hosts()) {
            jdbc.sql("""
                            insert into metering.settlement_parts
                                (txn_id, host_id, amount_paise, host_share_paise, minutes, host_earned, host_currency,
                                 fx_margin_paise, fx_quote_id, carried)
                            values (:txnId, :hostId, :amount, :share, :minutes, :earned, :hostCurrency, :margin,
                                    :quoteId, 0)
                            """)
                    .param("txnId", txnId)
                    .param("hostId", host.hostId())
                    .param("amount", host.amount().minorUnits())
                    .param("share", host.share().minorUnits())
                    .param("minutes", parts.get(host.hostId()).minutes())
                    .param("earned", host.earned().minorUnits())
                    .param("hostCurrency", host.earned().currencyCode())
                    .param("margin", host.margin().minorUnits())
                    .param("quoteId", host.quoteId())
                    .update();
        }
        jdbc.sql("update metering.metered_sessions set settlements = :number, paid_ahead = :paidAhead"
                        + " where session_id = :sessionId")
                .param("number", number)
                .param("paidAhead", paidAhead)
                .param("sessionId", session.sessionId())
                .update();
        return charged;
    }

    /**
     * What an earlier release left below a minor unit on the host's last part of the session; billing carries it now
     * (ADR 0098), and every part written since says 0.
     */
    private long carried(UUID sessionId, UUID hostId) {
        return jdbc.sql("""
                        select p.carried from metering.settlement_parts p
                        join metering.settlements s on s.txn_id = p.txn_id
                        where s.session_id = :sessionId and p.host_id = :hostId
                        order by s.window_number desc limit 1
                        """)
                .param("sessionId", sessionId)
                .param("hostId", hostId)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    /** The most more this session may be charged: its cap's remainder, and what its hold and balance can pay. */
    Money limit(Metered session) {
        var capLeft = session.maxSpend().minus(chargedNet(session));
        var payable = reservations
                .held(session.sessionId())
                .orElse(capLeft.none())
                .plus(reservations.available(session.renterId()));
        return capLeft.min(payable).orNone();
    }

    /** 30 minutes at the current attempt's price, but never past the spending cap. */
    private Money holdTarget(Metered session, Map<Integer, MeteredSessions.Attempt> attempts, Money chargedAfter) {
        var current = attempts.values().stream()
                .max(java.util.Comparator.comparingInt(MeteredSessions.Attempt::attempt))
                .orElseThrow();
        var ahead = reservations.renterCost(current.price().forMinutes(HOLD_MINUTES));
        return ahead.min(session.maxSpend().minus(chargedAfter)).orNone();
    }

    /** What the session has been charged so far, less what lost minutes gave back. */
    Money chargedNet(Metered session) {
        return chargedNet(List.of(session.sessionId()))
                .getOrDefault(session.sessionId(), session.maxSpend().none());
    }

    /** The same of each of these sessions; one never charged isn't in the map. */
    Map<UUID, Money> chargedNet(Collection<UUID> sessionIds) {
        var charged = new HashMap<UUID, Money>();
        jdbc.sql("""
                        select moved.session_id, m.currency, sum(moved.paise) as net from (
                            select session_id, amount_paise as paise from metering.settlements
                            where session_id in (:sessionIds)
                            union all
                            select session_id, -refunded_paise from metering.waivers where session_id in (:sessionIds)
                        ) moved join metering.metered_sessions m on m.session_id = moved.session_id
                        group by moved.session_id, m.currency
                        """).param("sessionIds", sessionIds).query(rs -> {
            charged.put(rs.getObject("session_id", UUID.class), Money.of(rs.getLong("net"), rs.getString("currency")));
        });
        return charged;
    }

    /**
     * Billable, unbilled, unwaived minutes before {@code windowEnd}, oldest first; a lost attempt's minutes after its
     * checkpoint count as waived even before they're marked.
     */
    private List<Minute> billable(UUID sessionId, @Nullable Instant windowEnd) {
        return jdbc.sql("""
                        select u.minute_index, u.minute_at, u.agent_attempt from metering.usage_minutes u
                        where u.session_id = :sessionId and u.agent_reported and u.lease_alive
                          and u.agent_attempt = u.lease_attempt and not u.billed and not u.waived
                          and (cast(:windowEnd as timestamptz) is null or u.minute_at < cast(:windowEnd as timestamptz))
                          and not exists (select 1 from metering.waivers w where w.session_id = u.session_id and %s)
                        order by u.minute_index
                        """.formatted(Waivers.WAIVED))
                .param("sessionId", sessionId)
                .param("windowEnd", windowEnd == null ? null : Timestamp.from(windowEnd))
                .query((rs, n) -> new Minute(
                        rs.getInt("minute_index"),
                        rs.getTimestamp("minute_at").toInstant(),
                        rs.getInt("agent_attempt")))
                .list();
    }
}
