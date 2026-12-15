package com.idleo.controlplane.flags.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.TestFlags;
import com.idleo.controlplane.TestTime;
import java.time.Duration;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * A flag changed while an instance couldn't hear the hint (starting, or Valkey away and back) reaches it once its
 * subscription is back, not at its next timed read (ADR 0056). The timer is set far off here, so only the catch-up can
 * pass this.
 */
@ControlPlaneTest
@TestPropertySource(properties = "flags.refresh-every=1h")
@DirtiesContext
class FlagHintCatchUpTests {

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    Flags flags;

    @Autowired
    @Qualifier("flagHints")
    RedisMessageListenerContainer hints;

    @Autowired
    @Qualifier("flagHintSubscription")
    SmartLifecycle subscription;

    @AfterEach
    void runEverythingAgain() {
        TestFlags.runAll(context);
    }

    @Test
    void aChangeNoHintReachedIsReadOnceTheSubscriptionIsBack() {
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(hints::isListening);
        subscription.stop();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> !hints.isListening());

        jdbc.update(
                "update flags.flags set paused = true, reason = 'a test pauses it', changed_at = ?"
                        + " where key = 'maintenance'",
                TestTime.sqlNow());
        redis.convertAndSend(FlagStore.CHANNEL, "changed");
        assertThat(flags.paused(Flag.MAINTENANCE))
                .as("no one was listening for that hint")
                .isFalse();

        subscription.start();
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> flags.paused(Flag.MAINTENANCE));
    }
}
