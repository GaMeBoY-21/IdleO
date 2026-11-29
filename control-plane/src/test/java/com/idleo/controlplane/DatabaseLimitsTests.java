package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Every connection the control plane holds has the server's own limits (ADR 0062): a statement is stopped after a
 * minute, and a transaction left idle, holding its locks, is ended after a minute, so one stuck request can't hold up
 * the rest.
 */
@ControlPlaneTest
class DatabaseLimitsTests {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void noStatementRunsAndNoTransactionSitsIdleBeyondAMinute() {
        assertThat(jdbc.queryForObject("show statement_timeout", String.class)).isEqualTo("1min");
        assertThat(jdbc.queryForObject("show idle_in_transaction_session_timeout", String.class))
                .isEqualTo("1min");
    }
}
