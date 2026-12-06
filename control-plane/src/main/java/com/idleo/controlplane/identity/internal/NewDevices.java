package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.identity.NewDeviceSignedIn;
import com.idleo.controlplane.identity.SecurityLog;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Records a sign-in, and announces one from a kind of device the account hasn't signed in from before (ADR 0026). What
 * it knows is the security log's own sign-ins ({@code device_family}), so nothing else is kept about a person's devices,
 * and one not used for the log's year is new again. An account with no such sign-in yet has nothing to compare with, so
 * its first is never announced. Called in the sign-in's transaction.
 */
@Component
class NewDevices {

    private final JdbcClient jdbc;
    private final SecurityLog security;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;

    NewDevices(JdbcClient jdbc, SecurityLog security, ApplicationEventPublisher events, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.security = security;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    private record Before(boolean any, boolean same) {}

    void signedIn(UUID userId) {
        var device = SignInDevice.current();
        var before = device == null
                ? new Before(false, false)
                : jdbc.sql("""
                                select count(*) > 0 as known, coalesce(bool_or(device_family = :family), false) as same
                                from identity.security_events
                                where user_id = :userId and kind = 'sign_in' and device_family is not null
                                """)
                        .param("family", device.family())
                        .param("userId", userId)
                        .query((rs, n) -> new Before(rs.getBoolean("known"), rs.getBoolean("same")))
                        .single();
        security.record(SecurityLog.Kind.SIGN_IN, userId);
        if (device != null && before.any() && !before.same()) {
            announce(userId, device.name());
        }
    }

    /** A command line was approved, and so will hold a key of its own: always told. */
    void commandLineApproved(UUID userId, String deviceName) {
        security.record(SecurityLog.Kind.CLI_SIGN_IN_APPROVED, userId);
        announce(userId, "The command line on " + deviceName);
    }

    private void announce(UUID userId, String device) {
        events.publishEvent(new NewDeviceSignedIn(userId, ids.newId(), device, Instant.now(clock)));
    }
}
