package com.idleo.controlplane.messaging.internal;

import com.idleo.controlplane.messaging.Blocks;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class BlockedPairs implements Blocks {

    private final JdbcClient jdbc;

    BlockedPairs(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<UUID> of(UUID userId) {
        return Set.copyOf(jdbc.sql("""
                        select case when t.renter_id = :user then t.host_id else t.renter_id end
                        from messaging.threads t
                        where (t.renter_id = :user or t.host_id = :user)
                          and exists (select 1 from messaging.blocks b where b.thread_id = t.id)
                        """).param("user", userId).query(UUID.class).list());
    }
}
