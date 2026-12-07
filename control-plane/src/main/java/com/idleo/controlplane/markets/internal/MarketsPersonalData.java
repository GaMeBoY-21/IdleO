package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.ExportRows;
import com.idleo.controlplane.PersonalData;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What screening found about a person (ADR 0037, ADR 0066): in their export, and deleted with the account unless an admin
 * confirmed it, which the law has us keep with the money records it explains.
 */
@Component
class MarketsPersonalData implements PersonalData {

    private final JdbcClient jdbc;
    private final ExportRows rows;

    MarketsPersonalData(JdbcClient jdbc, ExportRows rows) {
        this.jdbc = jdbc;
        this.rows = rows;
    }

    @Override
    public String module() {
        return "markets";
    }

    @Override
    public List<Group> summary(UUID userId) {
        return List.of();
    }

    @Override
    public List<Part> export(UUID userId) {
        return List.of(new Part("account", "sanctionsScreening", rows.list(jdbc, """
                        select list, entry_ref, listed_name, state, found_at, decided_at
                        from markets.sanctions_matches where user_id = :user order by found_at
                        """, Map.of("user", userId))));
    }

    @Override
    public void erase(UUID userId, ErasureStep step) {
        if (step == ErasureStep.DELETE_RECORDS) {
            jdbc.sql("delete from markets.sanctions_matches where user_id = :user and state <> 'confirmed'")
                    .param("user", userId)
                    .update();
        }
    }
}
