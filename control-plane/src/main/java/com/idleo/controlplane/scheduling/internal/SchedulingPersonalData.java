package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.ExportRows;
import com.idleo.controlplane.PersonalData;
import com.idleo.controlplane.hosts.HostOwners;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * An offer names the GPU it was for by the GPU's own uuid, a hardware id of the owner's machine (ADR 0037): erasing
 * the owner's account empties it. The GPU a renter waits to hear about (ADR 0087) is theirs: exported, and deleted. The offers stay, as the record of how sessions were matched.
 */
@Component
class SchedulingPersonalData implements PersonalData {

    private final JdbcClient jdbc;
    private final HostOwners owners;
    private final ExportRows rows;

    SchedulingPersonalData(JdbcClient jdbc, HostOwners owners, ExportRows rows) {
        this.rows = rows;
        this.jdbc = jdbc;
        this.owners = owners;
    }

    @Override
    public String module() {
        return "scheduling";
    }

    @Override
    public List<Group> summary(UUID userId) {
        return List.of();
    }

    @Override
    public List<Part> export(UUID userId) {
        return List.of(new Part(
                "account",
                "gpuWait",
                rows.list(
                        jdbc,
                        "select vram_mb, max_price_per_hour, currency, asked_at from scheduling.gpu_waits"
                                + " where user_id = :user",
                        Map.of("user", userId))));
    }

    @Override
    @Transactional
    public void erase(UUID userId, ErasureStep step) {
        var hosts =
                owners.ownedBy(userId).stream().map(HostOwners.OwnedHost::id).toList();
        if (step == ErasureStep.DELETE_RECORDS) {
            jdbc.sql("delete from scheduling.gpu_waits where user_id = :user")
                    .param("user", userId)
                    .update();
        }
        if (step == ErasureStep.DE_IDENTIFY && !hosts.isEmpty()) {
            jdbc.sql("update scheduling.offers set gpu_uuid = '' where host_id in (:hosts) and gpu_uuid <> ''")
                    .param("hosts", hosts)
                    .update();
        }
    }
}
