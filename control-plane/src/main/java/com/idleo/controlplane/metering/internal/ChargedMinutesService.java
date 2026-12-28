package com.idleo.controlplane.metering.internal;

import com.idleo.controlplane.metering.ChargedMinutes;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Reads {@code metering.usage_minutes} for {@link ChargedMinutes}. */
@Service
class ChargedMinutesService implements ChargedMinutes {

    private final JdbcClient jdbc;

    ChargedMinutesService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Attempt> of(UUID sessionId) {
        return jdbc.sql("""
                        select agent_attempt as attempt, count(*) as reported,
                               count(*) filter (where billed and not waived) as charged,
                               count(*) filter (where billed and not waived and avg_util_pct = 0) as idle,
                               round(avg(avg_util_pct)) as util
                        from metering.usage_minutes
                        where session_id = :session and agent_reported
                        group by agent_attempt order by agent_attempt
                        """)
                .param("session", sessionId)
                .query((rs, n) -> new Attempt(
                        rs.getInt("attempt"),
                        rs.getInt("reported"),
                        rs.getInt("charged"),
                        rs.getInt("idle"),
                        rs.getObject("util") == null ? null : rs.getInt("util")))
                .list();
    }
}
