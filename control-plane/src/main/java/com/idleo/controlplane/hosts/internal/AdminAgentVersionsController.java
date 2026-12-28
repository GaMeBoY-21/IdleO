package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.NoContactDetails;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.SemanticVersion;
import com.idleo.controlplane.hosts.AgentVersions;
import com.idleo.controlplane.identity.Approvals;
import com.idleo.controlplane.identity.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The Windows app's versions and where each stands (ADR 0094): the releases, the versions laptops run, and the marks.
 * Marking one, or taking a mark off, is a request another admin approves, with a reason for the audit log and words for
 * the version's hosts; with no one else to approve, it runs at once.
 */
@RestController
@ConditionalOnWebApplication
class AdminAgentVersionsController {

    static final String MARK = "agent_version.mark";

    private final JdbcClient jdbc;
    private final AgentVersions versions;
    private final AgentVersionMarks marks;
    private final Approvals approvals;

    AdminAgentVersionsController(
            JdbcClient jdbc, AgentVersions versions, AgentVersionMarks marks, Approvals approvals) {
        this.jdbc = jdbc;
        this.versions = versions;
        this.marks = marks;
        this.approvals = approvals;
    }

    /**
     * One version.
     *
     * @param id the version
     * @param state current, supported, must_update or blocked
     * @param mark what an admin marked it: must_update, blocked or none
     * @param hostMessage what its hosts are told, while it's marked
     * @param laptops how many laptops last ran it
     * @param version the mark's own version, for If-Match; 0 while it was never marked
     */
    record AdminAgentVersion(
            String id,
            String state,
            String mark,
            @Nullable String hostMessage,
            @Nullable String reason,
            @Nullable UUID changedBy,
            @Nullable Instant changedAt,
            long laptops,
            long version) {}

    record AdminAgentVersions(List<AdminAgentVersion> items) {}

    record MarkRequest(
            @NotBlank String mark,

            @Size(max = 300) @NoContactDetails @Nullable String hostMessage,

            @NotBlank @Size(min = 5, max = 500) @NoContactDetails
            String reason) {

        MarkRequest {
            hostMessage = hostMessage == null ? null : hostMessage.strip();
            reason = reason == null ? null : reason.strip();
        }
    }

    @RequiresPermission(AdminPermission.FLEET_READ)
    @GetMapping("/admin/v1/agent-versions")
    AdminAgentVersions list() {
        // Every release that had a rollout, every version a laptop runs and every one ever marked.
        var rows = jdbc.sql("""
                        with known as (
                            select release as name from hosts.agent_rollouts
                            union select release from hosts.agent_versions
                            union select agent_version from hosts.hosts
                                  where agent_version is not null and status <> 'removed')
                        select k.name, v.mark, v.host_message, v.reason, v.changed_by, v.changed_at, v.version,
                               (select count(*) from hosts.hosts h
                                where h.agent_version = k.name and h.status <> 'removed') as laptops
                        from known k left join hosts.agent_versions v on v.release = k.name
                        """)
                .query((rs, n) -> {
                    var name = rs.getString("name");
                    var mark = rs.getString("mark");
                    return new AdminAgentVersion(
                            name,
                            versions.of(name).state().name().toLowerCase(java.util.Locale.ROOT),
                            mark == null ? "none" : mark,
                            rs.getString("host_message"),
                            rs.getString("reason"),
                            rs.getObject("changed_by", UUID.class),
                            rs.getTimestamp("changed_at") == null
                                    ? null
                                    : rs.getTimestamp("changed_at").toInstant(),
                            rs.getLong("laptops"),
                            rs.getLong("version"));
                })
                .list();
        Comparator<AdminAgentVersion> newestFirst = Comparator.comparing((AdminAgentVersion row) ->
                        SemanticVersion.parse(row.id()).orElse(new SemanticVersion(0, 0, 0, null)))
                .reversed();
        return new AdminAgentVersions(
                rows.stream().sorted(newestFirst).limit(50).toList());
    }

    /** Asks to mark it, or to take its mark off: 202 with the request. */
    @RequiresPermission(value = AdminPermission.VERSIONS_MARK, record = "agent_version")
    @PostMapping("/admin/v1/agent-versions/{id}/mark")
    ResponseEntity<Approvals.AdminApproval> mark(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable String id,
            @Valid @RequestBody MarkRequest request) {
        AgentVersionMarks.requireVersion(id);
        var mark = AgentVersionMarks.Mark.of(request.mark());
        var before = marks.current(id);
        if (before == mark) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "Version " + id + " is marked that way already.");
        }
        var told = request.hostMessage() == null ? "" : request.hostMessage();
        if (mark != AgentVersionMarks.Mark.NONE && told.isBlank()) {
            throw ApiProblem.invalid("hostMessage", "says why, in plain words, for the version's hosts.");
        }
        long laptops = jdbc.sql(
                        "select count(*) from hosts.hosts where agent_version = :release and status <> 'removed'")
                .param("release", id)
                .query(Long.class)
                .single();
        return approvals.submit(
                admin,
                MARK,
                "agent_version",
                id,
                Map.of("id", id, "mark", mark.stored(), "hostMessage", told),
                List.of(
                        new Approvals.ApprovalChange("version " + id, before.stored(), mark.stored()),
                        new Approvals.ApprovalChange(
                                "laptops on it", String.valueOf(laptops), String.valueOf(laptops))),
                request.reason());
    }
}
