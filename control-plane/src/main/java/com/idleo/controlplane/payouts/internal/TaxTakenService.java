package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.billing.TaxTaken;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class TaxTakenService implements TaxTaken {

    private final JdbcClient jdbc;

    TaxTakenService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long deducted(UUID userId, Instant from, Instant to) {
        return jdbc.sql("""
                        select coalesce(sum(tds_paise), 0) from payouts.payouts
                        where user_id = :user and created_at >= :from and created_at < :to and status not in (:returned)
                        """)
                .param("user", userId)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .param("returned", TaxDeduction.RETURNED)
                .query(Long.class)
                .single();
    }
}
