package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.identity.AdminRecords;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The versions of what an admin changes in hosts (ADR 0051). */
@Component
class HostsAdminRecords implements AdminRecords {

    private final JdbcClient jdbc;

    HostsAdminRecords(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<String, Function<Map<String, String>, OptionalLong>> versions() {
        return Map.of(
                "agent_version",
                // Every version is a record, at 0 until it's first marked.
                variables -> {
                    var release = variables.getOrDefault("id", "");
                    if (com.idleo.controlplane.SemanticVersion.parse(release).isEmpty()) {
                        return java.util.OptionalLong.empty();
                    }
                    return java.util.OptionalLong.of(
                            jdbc.sql("select version from hosts.agent_versions where release = :release")
                                    .param("release", release)
                                    .query(Long.class)
                                    .optional()
                                    .orElse(0L));
                },
                "host",
                AdminRecords.byId(jdbc, "id", "select version from hosts.hosts where id = :id"),
                "rollout",
                variables -> jdbc.sql("select version from hosts.agent_rollouts where release = :release")
                        .param("release", variables.getOrDefault("id", ""))
                        .query(Long.class)
                        .optional()
                        .map(java.util.OptionalLong::of)
                        .orElse(java.util.OptionalLong.empty()));
    }
}
