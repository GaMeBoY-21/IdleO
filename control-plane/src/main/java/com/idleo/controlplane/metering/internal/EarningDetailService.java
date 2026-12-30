package com.idleo.controlplane.metering.internal;

import com.idleo.controlplane.billing.EarningDetails;
import com.idleo.controlplane.sessions.MeteredSessions;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Labels a host's ledger entries with the service and minutes behind them (ADR 0023). */
@Service
class EarningDetailService implements EarningDetails {

    private record Raw(UUID txnId, UUID hostId, UUID sessionId, int minutes) {}

    private final JdbcClient jdbc;
    private final MeteredSessions sessions;

    EarningDetailService(JdbcClient jdbc, MeteredSessions sessions) {
        this.jdbc = jdbc;
        this.sessions = sessions;
    }

    @Override
    public Map<Key, Detail> of(Collection<Key> keys) {
        if (keys.isEmpty()) {
            return Map.of();
        }
        var txns = keys.stream().map(Key::txnId).distinct().toList();
        var raw = new java.util.ArrayList<Raw>();
        raw.addAll(jdbc.sql("""
                        select p.txn_id, p.host_id, s.session_id, p.minutes
                        from metering.settlement_parts p
                        join metering.settlements s on s.txn_id = p.txn_id
                        where p.txn_id in (:txns)
                        """)
                .param("txns", txns)
                .query((rs, n) -> new Raw(
                        rs.getObject("txn_id", UUID.class),
                        rs.getObject("host_id", UUID.class),
                        rs.getObject("session_id", UUID.class),
                        rs.getInt("minutes")))
                .list());
        raw.addAll(jdbc.sql("""
                        select refund_txn, host_id, session_id, refunded_minutes from metering.waivers
                        where refund_txn in (:txns)
                        """)
                .param("txns", txns)
                .query((rs, n) -> new Raw(
                        rs.getObject("refund_txn", UUID.class),
                        rs.getObject("host_id", UUID.class),
                        rs.getObject("session_id", UUID.class),
                        rs.getInt("refunded_minutes")))
                .list());
        var names = sessions.serviceNames(
                raw.stream().map(Raw::sessionId).distinct().toList());
        var wanted = new java.util.HashSet<>(keys);
        var details = new HashMap<Key, Detail>();
        for (var row : raw) {
            var key = new Key(row.txnId(), row.hostId());
            if (wanted.contains(key)) {
                details.put(key, new Detail(names.get(row.sessionId()), row.minutes()));
            }
        }
        return details;
    }

    @Override
    public Map<UUID, Long> charged(UUID hostId, Collection<UUID> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        var charged = new HashMap<UUID, Long>();
        jdbc.sql("""
                        select s.session_id, sum(p.amount_paise) as paise
                        from metering.settlement_parts p
                        join metering.settlements s on s.txn_id = p.txn_id
                        where p.host_id = :host and s.session_id in (:sessions)
                        group by s.session_id
                        having not bool_or(p.fx_quote_id is not null)
                        """).param("host", hostId).param("sessions", sessionIds).query(rs -> {
            charged.put(rs.getObject("session_id", UUID.class), rs.getLong("paise"));
        });
        jdbc.sql("""
                        select session_id, sum(refunded_paise) as paise from metering.waivers
                        where host_id = :host and session_id in (:sessions)
                        group by session_id
                        """).param("host", hostId).param("sessions", sessionIds).query(rs -> {
            long back = rs.getLong("paise");
            charged.computeIfPresent(rs.getObject("session_id", UUID.class), (id, paise) -> paise - back);
        });
        return charged;
    }

    @Override
    public Minutes minutes(Collection<UUID> hostIds, Instant today, Instant week, Instant month) {
        if (hostIds.isEmpty()) {
            return new Minutes(0, 0, 0, 0);
        }
        var since = "coalesce(sum(%1$s), 0) as all_time,"
                + " coalesce(sum(%1$s) filter (where %2$s >= :today), 0) as today,"
                + " coalesce(sum(%1$s) filter (where %2$s >= :week), 0) as week,"
                + " coalesce(sum(%1$s) filter (where %2$s >= :month), 0) as month";
        var paid = minutes(
                "select " + since.formatted("p.minutes", "s.settled_at") + " from metering.settlement_parts p"
                        + " join metering.settlements s on s.txn_id = p.txn_id where p.host_id in (:hosts)",
                hostIds,
                today,
                week,
                month);
        var back = minutes(
                "select " + since.formatted("refunded_minutes", "created_at")
                        + " from metering.waivers where host_id in (:hosts)",
                hostIds,
                today,
                week,
                month);
        return new Minutes(
                Math.max(0, paid.today() - back.today()),
                Math.max(0, paid.week() - back.week()),
                Math.max(0, paid.month() - back.month()),
                Math.max(0, paid.all() - back.all()));
    }

    private Minutes minutes(String sql, Collection<UUID> hostIds, Instant today, Instant week, Instant month) {
        return jdbc.sql(sql)
                .param("hosts", hostIds)
                .param("today", Timestamp.from(today))
                .param("week", Timestamp.from(week))
                .param("month", Timestamp.from(month))
                .query((rs, n) -> new Minutes(
                        rs.getLong("today"), rs.getLong("week"), rs.getLong("month"), rs.getLong("all_time")))
                .single();
    }

    /** A settlement's minutes of work on one attempt. */
    private record Worked(UUID txnId, UUID sessionId, int attempt, Drawn drawn) {}

    @Override
    public DrawnLately drawn(Collection<UUID> hostIds, Instant today, Instant week, Instant month) {
        var from = week.isBefore(month) ? week : month;
        var ran = sessions.ranOn(hostIds, from);
        var mine = new java.util.HashSet<>(hostIds);
        var hosts = sessions.hostsByAttempt(ran);
        var sums = new Drawn[] {Drawn.NOTHING, Drawn.NOTHING, Drawn.NOTHING};
        if (!ran.isEmpty()) {
            // One row for each attempt and period it has minutes in: "since" is the latest period's start it falls in.
            jdbc.sql("""
                            select session_id, agent_attempt,
                                   (minute_at >= :today) as today, (minute_at >= :week) as week,
                                   (minute_at >= :month) as month,
                                   coalesce(sum(gpu_power_w), 0) as watts, count(gpu_power_w) as measured,
                                   count(*) - count(gpu_power_w) as unmeasured
                            from metering.usage_minutes
                            where session_id in (:sessions) and agent_reported and minute_at >= :from
                            group by session_id, agent_attempt, 3, 4, 5
                            """)
                    .param("sessions", ran)
                    .param("today", Timestamp.from(today))
                    .param("week", Timestamp.from(week))
                    .param("month", Timestamp.from(month))
                    .param("from", Timestamp.from(from))
                    .query(rs -> {
                        var host = hosts.getOrDefault(rs.getObject("session_id", UUID.class), Map.of())
                                .get(rs.getInt("agent_attempt"));
                        if (host == null || !mine.contains(host)) {
                            return;
                        }
                        var drawn = new Drawn(rs.getLong("watts"), rs.getLong("measured"), rs.getLong("unmeasured"));
                        var in = new boolean[] {rs.getBoolean("today"), rs.getBoolean("week"), rs.getBoolean("month")};
                        for (int i = 0; i < sums.length; i++) {
                            if (in[i]) {
                                sums[i] = sums[i].plus(drawn);
                            }
                        }
                    });
        }
        return new DrawnLately(sums[0], sums[1], sums[2]);
    }

    @Override
    public Map<Key, Drawn> drawnBySettlement(Collection<Key> keys) {
        var drawn = new HashMap<Key, Drawn>();
        if (keys.isEmpty()) {
            return drawn;
        }
        var txns = keys.stream().map(Key::txnId).distinct().toList();
        var wanted = new java.util.HashSet<>(keys);
        var rows = new java.util.ArrayList<Worked>();
        jdbc.sql("""
                        select settlement_txn, session_id, agent_attempt, coalesce(sum(gpu_power_w), 0) as watts,
                               count(gpu_power_w) as measured, count(*) - count(gpu_power_w) as unmeasured
                        from metering.usage_minutes
                        where settlement_txn in (:txns) and agent_reported
                        group by settlement_txn, session_id, agent_attempt
                        """).param("txns", txns).query(rs -> {
            rows.add(new Worked(
                    rs.getObject("settlement_txn", UUID.class),
                    rs.getObject("session_id", UUID.class),
                    rs.getInt("agent_attempt"),
                    new Drawn(rs.getLong("watts"), rs.getLong("measured"), rs.getLong("unmeasured"))));
        });
        var hosts = sessions.hostsByAttempt(
                rows.stream().map(Worked::sessionId).distinct().toList());
        for (var row : rows) {
            var host = hosts.getOrDefault(row.sessionId(), Map.of()).get(row.attempt());
            var key = host == null ? null : new Key(row.txnId(), host);
            if (key != null && wanted.contains(key)) {
                drawn.merge(key, row.drawn(), Drawn::plus);
            }
        }
        return drawn;
    }

    @Override
    public Map<LocalDate, Busy> busy(Collection<UUID> hostIds, Instant from, ZoneId zone) {
        if (hostIds.isEmpty()) {
            return Map.of();
        }
        var ran = jdbc.sql("""
                        select distinct s.session_id from metering.settlement_parts p
                        join metering.settlements s on s.txn_id = p.txn_id
                        where p.host_id in (:hosts) and s.settled_at >= :from
                        """)
                .param("hosts", hostIds)
                .param("from", Timestamp.from(from))
                .query(UUID.class)
                .list();
        if (ran.isEmpty()) {
            return Map.of();
        }
        // A session that moved ran on more than one laptop: only the attempts on these count.
        var hosts = sessions.hostsByAttempt(ran);
        var mine = new java.util.HashSet<>(hostIds);
        var sums = new java.util.TreeMap<LocalDate, long[]>(); // minutes, percent, minutes that gave one
        jdbc.sql("""
                        select (minute_at at time zone :zone)::date as day, session_id, agent_attempt,
                               count(*) as minutes, coalesce(sum(avg_util_pct), 0) as percent,
                               count(avg_util_pct) as said
                        from metering.usage_minutes
                        where session_id in (:sessions) and billed and not waived and minute_at >= :from
                        group by day, session_id, agent_attempt
                        """)
                .param("zone", zone.getId())
                .param("sessions", ran)
                .param("from", Timestamp.from(from))
                .query(rs -> {
                    var host = hosts.getOrDefault(rs.getObject("session_id", UUID.class), Map.of())
                            .get(rs.getInt("agent_attempt"));
                    if (host != null && mine.contains(host)) {
                        var sum = sums.computeIfAbsent(rs.getObject("day", LocalDate.class), day -> new long[3]);
                        sum[0] += rs.getLong("minutes");
                        sum[1] += rs.getLong("percent");
                        sum[2] += rs.getLong("said");
                    }
                });
        var days = new HashMap<LocalDate, Busy>();
        sums.forEach((day, sum) ->
                days.put(day, new Busy(sum[0], sum[2] == 0 ? null : (int) Math.round((double) sum[1] / sum[2]))));
        return days;
    }
}
