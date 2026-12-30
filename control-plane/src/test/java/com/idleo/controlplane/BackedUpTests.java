package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Money going out waits for the database's log to be archived, on a database that archives. */
class BackedUpTests {

    @Test
    void aRowIsInTheBackupsOnlyOnceALaterSegmentThanItsOwnHasBeenArchived() {
        try (var postgres = TestcontainersConfiguration.newPostgres()
                .withCommand("postgres", "-c", "fsync=off", "-c", "archive_mode=on", "-c", "archive_command=true")) {
            postgres.start();
            var jdbc = JdbcClient.create(
                    new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
            var backups = new BackedUp(jdbc);
            jdbc.sql("create table made (at pg_lsn default pg_current_wal_insert_lsn())")
                    .update();
            jdbc.sql("insert into made default values").update();
            var lsn = jdbc.sql("select at::text from made").query(String.class).single();

            assertThat(backups.holds(lsn)).isFalse();
            assertThat(backups.holds(null)).isTrue();

            // Its own segment, then the one after it.
            Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> {
                jdbc.sql("insert into made default values").update();
                jdbc.sql("select pg_switch_wal()::text").query(String.class).single();
                return backups.holds(lsn);
            });
        }
    }
}
