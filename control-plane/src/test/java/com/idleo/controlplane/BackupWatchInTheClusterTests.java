package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

/**
 * In the cluster the backups are CloudNativePG's (ADR 0047): the control plane watches no bucket there, even one it's
 * given, as it would read WAL-G's layout in a bucket written in Barman's, and page for a backup that happened.
 */
class BackupWatchInTheClusterTests {

    private static BackupWatch watch(String heldBy, SimpleMeterRegistry registry) {
        return new BackupWatch(
                new BackupProperties(
                        heldBy,
                        new BackupProperties.Storage(
                                "https://account.r2.example.invalid",
                                "backups",
                                "production",
                                "auto",
                                "reader",
                                "secret"),
                        Duration.ofMinutes(1),
                        false),
                JdbcClient.create(new SimpleDriverDataSource()),
                Clock.systemUTC(),
                registry);
    }

    @Test
    void whereCloudNativePgHoldsTheBackupsTheControlPlaneWatchesNoBucket() {
        var registry = new SimpleMeterRegistry();
        var watch = watch(BackupProperties.CLOUDNATIVE_PG, registry);

        assertThat(watch.fullAge()).isEmpty();
        assertThat(registry.find("backups.full.age").gauge()).isNull();
        assertThat(registry.find("backups.readable").gauge()).isNull();
        watch.destroy();
    }

    @Test
    void whereWalGHoldsThemItWatchesTheBucket() {
        var registry = new SimpleMeterRegistry();
        var watch = watch(BackupProperties.WAL_G, registry);

        assertThat(watch.fullAge()).isPresent();
        assertThat(registry.find("backups.full.age").gauge()).isNotNull();
        watch.destroy();
    }
}
