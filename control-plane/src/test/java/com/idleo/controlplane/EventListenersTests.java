package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.billing.WeekEarned;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** A batch of events is worked through a few at a time, and leaves database connections for everything else. */
@ControlPlaneTest
class EventListenersTests {

    private static final int EVENTS = 300;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void aBatchOfEventsNeverTakesEveryConnection() throws Exception {
        var week = LocalDate.of(2026, 11, 30);
        var owners = Stream.generate(UUID::randomUUID).limit(EVENTS).toList();
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(
                        status -> owners.forEach(owner -> events.publishEvent(new WeekEarned(owner, week, 100, 1))));

        // While they're delivered, a request beside them gets a connection at once (the test's pool gives up after 2
        // s).
        var ids = owners.toArray(UUID[]::new);
        var deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        var slowest = Duration.ZERO;
        int told;
        do {
            var asked = System.nanoTime();
            told = jdbc.queryForObject(
                    "select count(*) from notifications.notifications where user_id = any(?)", Integer.class, (Object)
                            ids);
            var took = Duration.ofNanos(System.nanoTime() - asked);
            slowest = took.compareTo(slowest) > 0 ? took : slowest;
            Thread.sleep(5);
        } while (told < EVENTS && System.nanoTime() < deadline);

        assertThat(told).isEqualTo(EVENTS);
        assertThat(slowest).isLessThan(Duration.ofSeconds(1));
    }
}
