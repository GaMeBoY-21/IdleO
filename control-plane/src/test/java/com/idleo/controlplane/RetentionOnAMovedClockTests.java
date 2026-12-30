package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Each retention rule on a moved clock (docs/reference/personal-data-map.md "What we promise, and what proves it"): a row
 * dated long before anything else in the database is kept a day short of the rule's period and gone a day past it. A rule
 * takes the time it runs at, so no clock moves. The rules with more to them than a date are proved where they live:
 * checkpoints and outputs (SessionFilesRetentionTests), uploads (UploadApiTests), exports (ExportTests),
 * idempotency-keys (IdempotencyKeysRetentionTests), message-deleted-words (MessagingConversationTests).
 */
@ControlPlaneTest
class RetentionOnAMovedClockTests {

    /** A row to seed: its table, the column the rule measures from, the period's setting, and what else it must have. */
    record Case(String rule, String table, String since, String period, Map<String, Object> also) {
        Case with(String column, Object value) {
            var more = new LinkedHashMap<>(also);
            more.put(column, value);
            return new Case(rule, table, since, period, more);
        }

        @Override
        public String toString() {
            return rule;
        }
    }

    static List<Case> cases() {
        return List.of(
                row("agent-commands", "agentgateway.agent_commands", "created_at", Map.of("status", "acked")),
                row("presence-changes", "agentgateway.presence_changes", "at", Map.of("state", "online")),
                row("health-days", "agentgateway.health_days", "day", Map.of()),
                row("gpu-health", "hosts.gpu_health", "measured_at", Map.of()),
                row("reconciliation-runs", "billing.reconciliation_runs", "finished_at", Map.of()),
                row("topup-failures", "billing.topup_failures", "failed_at", Map.of()),
                row("host-links", "hosts.host_links", "expires_at", Map.of()),
                row("install-events", "hosts.install_events", "received_at", Map.of("outcome", "passed")),
                row("self-test-results", "hosts.self_test_results", "reported_at", Map.of()),
                row("self-test-runs", "hosts.self_test_runs", "requested_at", Map.of("requested_by_kind", "owner"))
                        .with("state", "passed")
                        .with("finished_at", Timestamp.from(Instant.EPOCH)),
                row("cli-logins", "identity.cli_logins", "expires_at", Map.of()),
                row("invite-codes", "identity.invite_codes", "expires_at", Map.of()),
                row("activation-attempts", "identity.activation_attempts", "attempted_at", Map.of()),
                row("admin-code-attempts", "identity.admin_code_attempts", "attempted_at", Map.of()),
                row("admin-sessions", "identity.admin_sessions", "ended_at", Map.of()),
                row("phone-code-requests", "identity.phone_code_requests", "asked_at", Map.of("country", "IN")),
                row("email-codes", "identity.email_codes", "asked_at", Map.of()),
                row("passkey-challenges", "identity.user_passkey_challenges", "expires_at", Map.of("kind", "register")),
                row("passkey-proofs", "identity.passkey_proofs", "proved_at", Map.of()),
                row("way-in-permits", "identity.way_in_permits", "until", Map.of("way", "email")),
                legal("security-events", "identity.security_events", "at", "security-events")
                        .with("kind", "sign_in"),
                legal("personal-data-access", "identity.personal_data_access", "at", "security-events"),
                legal("registry-tokens", "images.registry_logins", "last_used_at", "registry-tokens"),
                row("images", "images.images", "created_at", Map.of("state", "ready")),
                row("image-scans", "images.scans", "checked_at", Map.of("digest", "sha256:" + "0".repeat(64))),
                row("message-threads", "messaging.threads", "active_at", Map.of()),
                row("notifications", "notifications.notifications", "created_at", Map.of("email_wanted", false))
                        .with("in_app", true)
                        .with("link", "/x"),
                row("gpu-waits", "scheduling.gpu_waits", "asked_at", Map.of()),
                row("offers", "scheduling.offers", "created_at", Map.of("status", "accepted")),
                row("paired-rentals", "trust.paired_rentals", "raised_at", Map.of()),
                row("test-jobs", "trust.test_jobs", "ended_at", Map.of("state", "passed")),
                legal("behaviour-samples", "trust.behavior_samples", "at", "behaviour"),
                legal("session-evidence", "trust.session_evidence", "looked_at", "behaviour"),
                legal("abuse-reviews", "trust.abuse_items", "resolved_at", "abuse-reviews")
                        .with("state", "confirmed")
                        .with("action", "none"),
                legal("support-tickets", "support.tickets", "resolved_at", "support-tickets")
                        .with("status", "resolved")
                        .with("topic", "privacy"),
                row("event-publications", "modulith.event_publication", "completion_date", Map.of()));
    }

    @Autowired
    List<RetentionRule> rules;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    Environment environment;

    @Autowired
    Clock clock;

    @ParameterizedTest
    @MethodSource("cases")
    void keepsItForItsPeriodAndNoLonger(Case row) {
        var rule = rules.stream()
                .filter(each -> each.name().equals(row.rule()))
                .findFirst()
                .orElseThrow();
        var period = DurationStyle.detectAndParse(
                Objects.requireNonNull(environment.getProperty(row.period()), row.period()));
        // Long before anything another test made, so running the rule then touches nothing of theirs.
        var then = clock.instant().minus(Duration.ofDays(9000));
        var kept = insert(row, then);
        if (row.rule().equals("reconciliation-runs")) {
            insert(row, clock.instant()); // The latest run is always kept: ours mustn't be the latest.
        }

        rule.apply(then.plus(period).minus(Duration.ofDays(1)));
        assertThat(exists(row.table(), kept)).as("a day short of %s", period).isTrue();

        rule.apply(then.plus(period).plus(Duration.ofDays(1)));
        assertThat(exists(row.table(), kept)).as("a day past %s", period).isFalse();
    }

    private boolean exists(String table, String ctid) {
        return jdbc.sql("select exists (select 1 from " + table + " where ctid = cast(:ctid as tid))")
                .param("ctid", ctid)
                .query(Boolean.class)
                .single();
    }

    /** A row with everything the table insists on, dated {@code at}; its ctid. Foreign keys are off for it alone. */
    private String insert(Case row, Instant at) {
        var values = new LinkedHashMap<String, Object>();
        var schema = row.table().substring(0, row.table().indexOf('.'));
        var table = row.table().substring(schema.length() + 1);
        var dated = new ArrayList<String>();
        var columns = jdbc.sql("""
                        select column_name, data_type, is_nullable, column_default
                        from information_schema.columns
                        where table_schema = :schema and table_name = :table and is_generated = 'NEVER'
                          and identity_generation is null
                        """)
                .param("schema", schema)
                .param("table", table)
                .query((rs, n) -> {
                    var name = rs.getString("column_name");
                    var type = rs.getString("data_type");
                    // Its times too, over their default of now: a row can't end before it began.
                    if (rs.getString("is_nullable").equals("NO")
                            && (rs.getString("column_default") == null || type.startsWith("timestamp"))) {
                        values.put(name, any(type, at));
                    }
                    if (type.equals("date")) {
                        dated.add(name);
                    }
                    return name;
                })
                .list();
        assertThat(columns).contains(row.since());
        // A day is the UTC one, whatever zone this machine keeps.
        values.put(
                row.since(),
                dated.contains(row.since())
                        ? java.sql.Date.valueOf(LocalDate.ofInstant(at, ZoneOffset.UTC))
                        : Timestamp.from(at));
        values.putAll(row.also());
        var names = new ArrayList<>(values.keySet());
        var sql = "insert into " + row.table() + " (" + String.join(", ", names) + ") values ("
                + String.join(
                        ", ",
                        names.stream()
                                .map(name ->
                                        values.get(name) instanceof Json ? "cast(:" + name + " as jsonb)" : ":" + name)
                                .toList())
                + ") returning ctid::text";
        return Objects.requireNonNull(transactions.execute(tx -> {
            jdbc.sql("set local session_replication_role = replica").update();
            var statement = jdbc.sql(sql);
            for (var name : names) {
                var value = values.get(name);
                statement = statement.param(name, value instanceof Json json ? json.text() : value);
            }
            return statement.query(String.class).single();
        }));
    }

    private record Json(String text) {}

    private static Object any(String type, Instant at) {
        return switch (type) {
            case "uuid" -> UUID.randomUUID();
            case "integer", "bigint", "smallint", "numeric", "double precision", "real" -> 1;
            case "boolean" -> false;
            case "jsonb", "json" -> new Json("{}");
            case "bytea" -> {
                var bytes = new byte[32];
                new SecureRandom().nextBytes(bytes);
                yield bytes;
            }
            case "date" -> java.sql.Date.valueOf("2000-01-01");
            case "ARRAY" -> new String[0];
            default -> type.startsWith("timestamp") ? Timestamp.from(at) : "x" + UUID.randomUUID();
        };
    }

    private static Case row(String rule, String table, String since, Map<String, Object> also) {
        return new Case(rule, table, since, "retention.periods." + rule, also);
    }

    private static Case legal(String rule, String table, String since, String setting) {
        return new Case(rule, table, since, "legal.retention." + setting, Map.of());
    }
}
