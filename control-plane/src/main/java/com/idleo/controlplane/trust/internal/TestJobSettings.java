package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.hosts.HostTests;
import com.idleo.controlplane.sessions.PlatformJobs;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Whether our test jobs run (ADR 0093): they do once they have an account to be booked by, a day's money, and a published image
 * to run on.
 */
@Component
@EnableConfigurationProperties(TestJobSettings.Properties.class)
class TestJobSettings implements HostTests {

    /**
     * {@code trust.test-jobs}.
     *
     * @param accountId the account they're booked by: an ordinary renter account of ours, with credit an admin gave it
     * @param dailyCap the most the jobs of any 24 hours may cost together, in minor units of that account's currency; 0 is off
     * @param every how often what's due is looked for
     */
    @ConfigurationProperties("trust.test-jobs")
    record Properties(@Nullable UUID accountId, long dailyCap, Duration every) {

        Properties {
            if (dailyCap < 0) {
                throw new IllegalArgumentException("trust.test-jobs.daily-cap can't be negative");
            }
        }
    }

    private final Properties properties;
    private final PlatformJobs jobs;

    TestJobSettings(Properties properties, PlatformJobs jobs) {
        this.properties = properties;
        this.jobs = jobs;
    }

    @Override
    public Optional<UUID> account() {
        return properties.accountId() != null && properties.dailyCap() > 0 && jobs.offered()
                ? Optional.of(properties.accountId())
                : Optional.empty();
    }

    long dailyCap() {
        return properties.dailyCap();
    }
}
