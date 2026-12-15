package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.WorkQueue;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * What trust has waiting (ADR 0053): abuse flags, the sooner when their session is still running, reports, appeals and
 * hosts whose renters say something is wrong.
 */
@Configuration(proxyBeanMethods = false)
class TrustWorkQueues {

    @Bean
    WorkQueue abuseQueue(JdbcClient jdbc) {
        return queue(
                "abuse",
                AdminPermission.ABUSE_READ,
                () -> jdbc.sql("""
                        select a.id, a.session_id, a.renter_id, a.created_at, a.updated_at,
                               not exists (select 1 from trust.ended_sessions e where e.session_id = a.session_id) as running
                        from trust.abuse_items a where a.state = 'open'
                        """)
                        .query((rs, n) -> {
                            var id = rs.getObject("id", UUID.class);
                            var running = rs.getBoolean("running");
                            return new WorkQueue.Item(
                                    id.toString(),
                                    "session",
                                    rs.getObject("session_id", UUID.class),
                                    rs.getObject("renter_id", UUID.class),
                                    running ? "Abuse flag on a running session" : "Abuse flag",
                                    "/admin/abuse/?id=" + id,
                                    running ? "abuse-running" : "abuse",
                                    rs.getTimestamp("created_at").toInstant(),
                                    null,
                                    false,
                                    null,
                                    rs.getTimestamp("updated_at").toInstant(),
                                    running);
                        })
                        .list());
    }

    @Bean
    WorkQueue reportQueue(JdbcClient jdbc) {
        return queue(
                "report",
                AdminPermission.DISPUTES_READ,
                () -> jdbc.sql("""
                        select id, session_id, renter_id, reason, created_at from trust.disputes where state = 'open'
                        """)
                        .query((rs, n) -> {
                            var id = rs.getObject("id", UUID.class);
                            return new WorkQueue.Item(
                                    id.toString(),
                                    "session",
                                    rs.getObject("session_id", UUID.class),
                                    rs.getObject("renter_id", UUID.class),
                                    "Report: " + rs.getString("reason").replace('_', ' '),
                                    "/admin/disputes/?id=" + id,
                                    "report",
                                    rs.getTimestamp("created_at").toInstant(),
                                    null,
                                    false,
                                    null,
                                    null,
                                    false);
                        })
                        .list());
    }

    @Bean
    WorkQueue appealQueue(JdbcClient jdbc) {
        return queue(
                "appeal",
                AdminPermission.APPEALS_DECIDE,
                () -> jdbc.sql("""
                        select id, user_id, created_at from trust.appeals where state = 'open'
                        """)
                        .query((rs, n) -> {
                            var id = rs.getObject("id", UUID.class);
                            var user = rs.getObject("user_id", UUID.class);
                            return new WorkQueue.Item(
                                    id.toString(),
                                    "user",
                                    user,
                                    user,
                                    "An appeal",
                                    "/admin/appeals/?id=" + id,
                                    "appeal",
                                    rs.getTimestamp("created_at").toInstant(),
                                    null,
                                    false,
                                    null,
                                    null,
                                    false);
                        })
                        .list());
    }

    /**
     * Hosts whose renters say something is wrong (ADR 0028's addendum): a shown average under 3.5 over 10 ratings or
     * more, or 3 problem tags of one kind in 7 days. The item opens the host's record, where an admin warns, pauses or
     * reviews it as for anything else; nothing here acts by itself. Closed from the inbox, audited.
     */
    @Bean
    WorkQueue hostQualityQueue(JdbcClient jdbc, AuditTrail audit, Clock clock) {
        return new WorkQueue() {
            @Override
            public String type() {
                return "host-quality";
            }

            @Override
            public AdminPermission permission() {
                return AdminPermission.RATINGS_READ;
            }

            @Override
            public List<Item> open() {
                return jdbc.sql("""
                                select id, host_id, detail, opened_at from trust.host_quality_items
                                where closed_at is null
                                """)
                        .query((rs, n) -> {
                            var host = rs.getObject("host_id", UUID.class);
                            return new WorkQueue.Item(
                                    rs.getObject("id", UUID.class).toString(),
                                    "host",
                                    host,
                                    null,
                                    "Host quality: " + rs.getString("detail"),
                                    "/admin/hosts/?id=" + host,
                                    "host-quality",
                                    rs.getTimestamp("opened_at").toInstant(),
                                    null,
                                    false,
                                    null,
                                    null,
                                    false);
                        })
                        .list();
            }

            @Override
            public boolean hasStatus() {
                return true;
            }

            /** Resolved closes it; it never waits on anyone, so the other states leave it open. */
            @Override
            public void status(String sourceId, String status, String reason, UUID admin) {
                if (!"resolved".equals(status)) {
                    return;
                }
                var closed = jdbc.sql("""
                                update trust.host_quality_items
                                set closed_at = :now, closed_by = :admin, close_note = :reason
                                where id = :id and closed_at is null
                                """)
                        .param("now", Timestamp.from(clock.instant()))
                        .param("admin", admin)
                        .param("reason", reason)
                        .param("id", UUID.fromString(sourceId))
                        .update();
                if (closed == 1) {
                    audit.record(new AuditTrail.Entry(
                            new AuditTrail.Actor(AuditTrail.Actor.Kind.ADMIN, admin, admin.toString()),
                            "host-quality.close",
                            "host_quality_item",
                            sourceId,
                            reason,
                            Map.of("state", "open"),
                            Map.of("state", "closed")));
                }
            }
        };
    }

    private static WorkQueue queue(
            String type, AdminPermission permission, java.util.function.Supplier<List<WorkQueue.Item>> open) {
        return new WorkQueue() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public AdminPermission permission() {
                return permission;
            }

            @Override
            public List<Item> open() {
                return open.get();
            }
        };
    }
}
