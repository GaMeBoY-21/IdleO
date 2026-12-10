package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.WorkQueue;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Accounts held after a sign-in by a recycled number with no email to check (ADR 0068), until support clears or refuses
 * the number on the console's number checks screen.
 */
@Component
class NumberCheckWorkQueue implements WorkQueue {

    private final JdbcClient jdbc;

    NumberCheckWorkQueue(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String type() {
        return "number-check";
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.USERS_READ;
    }

    @Override
    public List<Item> open() {
        return jdbc.sql("select id, number_check_since from identity.users where number_check = 'support'")
                .query((rs, n) -> {
                    var user = rs.getObject("id", UUID.class);
                    return new Item(
                            user.toString(),
                            "user",
                            user,
                            user,
                            "Check who has this account's phone number",
                            "/admin/number-checks/?id=" + user,
                            "number-check",
                            rs.getTimestamp("number_check_since").toInstant(),
                            null,
                            false,
                            null,
                            null,
                            false);
                })
                .list();
    }
}
