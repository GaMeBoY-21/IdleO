package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.AccountCurrencyUse;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** A machine is listed in its owner's country and currency (ADR 0066): they remove it before they move. */
@Component
class HostsCurrencyUse implements AccountCurrencyUse {

    private final JdbcClient jdbc;

    HostsCurrencyUse(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<String> inUse(UUID userId) {
        boolean hosting = jdbc.sql(
                        "select exists (select 1 from hosts.hosts where owner_user_id = :user and status <> 'removed')")
                .param("user", userId)
                .query(Boolean.class)
                .single();
        return hosting
                ? Optional.of("You have a laptop listed in your country. Remove it first, then change country.")
                : Optional.empty();
    }
}
