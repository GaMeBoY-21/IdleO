package com.idleo.controlplane;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The connections beside the application's own (ADR 0065), which in a cluster go through the pooler, where a connection is a
 * different one each transaction:
 *
 * <ul>
 *   <li><b>standby</b> ({@link Standby}, {@code database.standby-url}): the reports', so they never wait for the API's nor take
 *       them. Its address names the standby first and the primary after it: while the standby is gone, or is the new primary,
 *       reports read that.
 *   <li><b>direct</b> ({@code database.direct-url}): the primary itself, for what belongs to one connection beyond a
 *       transaction, the job locks ({@link OneAtATime}), and nothing else.
 * </ul>
 *
 * <p>Without an address (development, the tests, operator commands) each is the application's own database.
 */
@Configuration(proxyBeanMethods = false)
class DatabaseConnections {

    /** Closes with the application; not a {@code DataSource} bean, which would stand beside the application's own. */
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
        return open("standby", url, connections, options + " -c default_transaction_read_only=on", database);
    }

    @Bean
    Pool directPool(
            @Value("${database.direct-url:}") String url,
            @Value("${database.direct-connections}") int connections,
            @Value("${spring.datasource.hikari.data-source-properties.options}") String options,
            DataSourceProperties database) {
        return open("direct", url, connections, options, database);
    }

    private static Pool open(String name, String url, int connections, String options, DataSourceProperties database) {
        if (url.isBlank()) {
            return new Pool(null);
        }
        var config = new HikariConfig();
        config.setPoolName(name);
        config.setJdbcUrl(url);
        config.setUsername(database.determineUsername());
        config.setPassword(database.determinePassword());
        config.setMaximumPoolSize(connections);
        // Opened as they're needed, and closed a minute after: most of the time there are none.
        config.setMinimumIdle(0);
        config.setIdleTimeout(60_000);
        config.setConnectionTimeout(10_000);
        // Opened again within a few minutes of a failover, when the standby is the primary.
        config.setMaxLifetime(300_000);
        // The application starts without them.
        config.setInitializationFailTimeout(-1);
        config.addDataSourceProperty("options", options);
        return new Pool(new HikariDataSource(config));
    }

    @Bean(defaultCandidate = false)
    @Standby
    JdbcClient standbyJdbcClient(@Qualifier("standbyPool") Pool standbyPool, JdbcClient application) {
        return standbyPool.connections() == null ? application : JdbcClient.create(standbyPool.connections());
    }

    @Bean(defaultCandidate = false)
    @Qualifier("direct")
    JdbcTemplate directJdbcTemplate(@Qualifier("directPool") Pool directPool, JdbcTemplate application) {
        return directPool.connections() == null ? application : new JdbcTemplate(directPool.connections());
    }
}
