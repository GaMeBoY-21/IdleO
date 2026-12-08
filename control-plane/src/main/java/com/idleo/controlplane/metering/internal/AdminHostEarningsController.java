package com.idleo.controlplane.metering.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.RequiresPermission;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** What a host's page reads of what it earned (ADR 0052): what it was settled, whoever it was paid to. */
@RestController
@ConditionalOnWebApplication
class AdminHostEarningsController {

    private final JdbcClient jdbc;

    AdminHostEarningsController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What one currency's renters were charged, and the host's share of it, both in that currency. */
    record AdminHostEarned(String currency, long chargedPaise, long hostSharePaise, long minutes) {}

    /** Renters pay in their own currencies, which are never added together (ADR 0066): one row for each. */
    record AdminHostEarnings(List<AdminHostEarned> earned, long minutes) {}

    @RequiresPermission(AdminPermission.MONEY_READ)
    @GetMapping("/admin/v1/hosts/{id}/earnings")
    AdminHostEarnings earnings(@PathVariable UUID id) {
        var earned = jdbc.sql("""
                        select s.currency, sum(p.amount_paise) charged, sum(p.host_share_paise) share, sum(p.minutes) minutes
                        from metering.settlement_parts p
                        join metering.settlements s on s.txn_id = p.txn_id
                        where p.host_id = :id
                        group by s.currency order by s.currency
                        """)
                .param("id", id)
                .query((rs, n) -> new AdminHostEarned(
                        rs.getString("currency"), rs.getLong("charged"), rs.getLong("share"), rs.getLong("minutes")))
                .list();
        return new AdminHostEarnings(
                earned, earned.stream().mapToLong(AdminHostEarned::minutes).sum());
    }
}
