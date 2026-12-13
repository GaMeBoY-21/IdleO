package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.AdminReason;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.CurrentUser;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A person's usernames in the console (ADR 0077): every name the account has held, and Trust &amp; Safety's reset of an
 * abusive or impersonating one. The username itself is on the user's record ({@code /admin/v1/users/{id}}).
 */
@RestController
@RequestMapping("/admin/v1/users/{id}/usernames")
@ConditionalOnWebApplication
class AdminUsernamesController {

    private final UsernameStore usernames;
    private final AuditTrail audit;
    private final org.springframework.jdbc.core.simple.JdbcClient jdbc;

    AdminUsernamesController(
            UsernameStore usernames, AuditTrail audit, org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        this.usernames = usernames;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /**
     * One name the account held.
     *
     * @param releasedAt when it stopped being theirs; null for the one they hold now
     * @param releasedBecause {@code renamed} by them, {@code renamed_by_admin} by Trust &amp; Safety's reset
     */
    record HeldName(
            String name,
            Instant claimedAt,
            @Nullable Instant releasedAt,

            @Schema(allowableValues = {"renamed", "renamed_by_admin"}) @Nullable
            String releasedBecause) {}

    /** Every name, newest first; each stays retired for good once released. */
    record UsernameHistory(@Nullable String username, List<HeldName> names) {}

    @RequiresPermission(AdminPermission.USERS_READ)
    @GetMapping
    UsernameHistory history(@PathVariable UUID id) {
        exists(id);
        return new UsernameHistory(
                usernames.of(id).orElse(null),
                usernames.history(id).stream()
                        .map(held ->
                                new HeldName(held.name(), held.claimedAt(), held.releasedAt(), held.releasedBecause()))
                        .toList());
    }

    /**
     * Resets the account's username: it's retired for good, the person is told why and chooses a new one at their next
     * request. 409 {@code action-refused} when the account holds none.
     */
    @RequiresPermission(value = AdminPermission.USERNAMES_RESET, record = "user")
    @PostMapping("/reset")
    UsernameHistory reset(
            @AuthenticationPrincipal CurrentUser admin,
            @PathVariable UUID id,
            @Valid @RequestBody AdminReason request) {
        exists(id);
        if (!usernames.reset(id, request.reason(), audit.admin(admin))) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "The account has no username to reset.");
        }
        return history(id);
    }

    private void exists(UUID id) {
        var found = jdbc.sql("select exists (select 1 from identity.users where id = :id)")
                .param("id", id)
                .query(Boolean.class)
                .single();
        if (!found) {
            throw ApiProblem.of(Problem.NOT_FOUND, "There's no such user.");
        }
    }
}
