package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.AdminList;
import com.idleo.controlplane.AdminListing;
import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.RequiresPermission;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Accounts with a recycled-number check (ADR 0068), for support to decide: {@code support} waits for support to clear or
 * refuse the number ({@code POST /admin/v1/users/{id}/number-check/clear} and {@code /refuse}); {@code refused} is one
 * support refused; {@code email} waits for the person's own email sign-in, and support has nothing to do with it.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/admin/v1/number-checks")
class AdminNumberChecksController {

    static final AdminListing LIST = AdminListing.of("number-checks", AdminPermission.USERS_READ, true)
            .noBulk("Each one is someone's account and money, decided after talking to them.")
            .select("u.id, u.version, u.display_name, u.phone_number, u.status, u.number_check, u.number_check_since")
            .from("identity.users u")
            .always("u.number_check is not null")
            .id("u.id")
            .sort("since", AdminListing.Type.TIME, "u.number_check_since")
            .sortedBy("since", false)
            .filter("state", "u.number_check = cast(:state as text)")
            .csv("userId", "u.id")
            .csv("state", "u.number_check")
            .csv("since", "u.number_check_since")
            .build();

    private final JdbcClient jdbc;

    AdminNumberChecksController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One account's check.
     *
     * @param version the account's, for If-Match on clear and refuse
     * @param phoneNumber the number that signed in, masked to its last digits
     * @param state {@code support}, {@code refused} or {@code email}
     * @param since when the check began, or when support refused it
     */
    record AdminNumberCheck(
            UUID userId,
            long version,
            @Nullable String displayName,
            @Nullable String phoneNumber,
            String status,
            String state,
            Instant since) {}

    record AdminNumberCheckPage(
            List<AdminNumberCheck> checks, @Nullable String nextCursor) {}

    /** {@code state} is support, refused or email; {@code sort} is since, oldest first unless {@code since:desc}. */
    @RequiresPermission(AdminPermission.USERS_READ)
    @AdminList("number-checks")
    @GetMapping
    AdminNumberCheckPage list(
            @RequestParam(required = false) @Nullable String state,
            @RequestParam(required = false) @Nullable String sort,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(required = false) @Nullable Integer limit) {
        var page = LIST.page(
                jdbc, AdminListing.Asked.of(sort, "state", state), cursor, limit, AdminNumberChecksController::check);
        return new AdminNumberCheckPage(page.rows(), page.nextCursor());
    }

    private static AdminNumberCheck check(ResultSet rs, int n) throws SQLException {
        return new AdminNumberCheck(
                rs.getObject("id", UUID.class),
                rs.getLong("version"),
                rs.getString("display_name"),
                rs.getString("phone_number"),
                rs.getString("status"),
                rs.getString("number_check"),
                rs.getTimestamp("number_check_since").toInstant());
    }
}
