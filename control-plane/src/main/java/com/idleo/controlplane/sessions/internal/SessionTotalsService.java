package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.sessions.SessionTotals;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class SessionTotalsService implements SessionTotals {

    private final JdbcClient jdbc;

    SessionTotalsService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Counted from the partial index on {@code started_at}, never the table. */
    @Override
    public long everRun() {
        return jdbc.sql("select count(started_at) from sessions.sessions where started_at is not null")
                .query(Long.class)
                .single();
    }
}
