package com.idleo.controlplane;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The standby's connections ({@link Standby}), a few of its own, so reports never wait for the API's nor take them. The address
 * ({@code database.standby-url}) names the standby first and the primary after it: while the standby is gone, or is the new
 * primary, reports read that. Without an address (development, the tests, operator commands) it is the database itself.
 */
@Configuration(proxyBeanMethods = false)
class StandbyDatabase {

    /** Closes the pool with the application; not a {@code DataSource} bean, which would stand beside the application's own. */
    record Pool(@Nullable HikariDataSource connections) implements AutoCloseable {
        @Override
        public void close() {
            if (connections != null) {
                connections.close();
            }
        }
    }

    @Bean
    Pool standbyPool(
            @Value("${database.standby-url:}") String url,
            @Value("${database.standby-connections}") int connections,
            @Value("${spring.datasource.hikari.data-source-properties.options}") String options,
            DataSourceProperties database) {
        if (url.isBlank()) {
            return new Pool(null);
        }
        var config = new HikariConfig();
        config.setPoolName("standby");
        config.setJdbcUrl(url);
        config.setUsername(database.determineUsername());
        config.setPassword(database.determinePassword());
        config.setMaximumPoolSize(connections);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(10_000);
        config.setReadOnly(true);
        // Found again a few minutes after a failover, when the standby is the primary.
        config.setMaxLifetime(300_000);
        // Reports wait for the standby, never the application for them: it starts without it.
        config.setInitializationFailTimeout(-1);
        config.addDataSourceProperty("options", options + " -c default_transaction_read_only=on");
        return new Pool(new HikariDataSource(config));
    }

    @Bean(defaultCandidate = false)
    @Standby
    JdbcClient standbyJdbcClient(Pool standbyPool, JdbcClient primary) {
        return standbyPool.connections() == null ? primary : JdbcClient.create(standbyPool.connections());
    }
}
