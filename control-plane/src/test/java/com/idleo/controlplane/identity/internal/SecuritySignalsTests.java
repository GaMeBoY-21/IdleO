package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.SecurityLog;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the security alerts read (ops/alerts/security.yaml): every security event counted by its kind, and admin access
 * granted, whoever granted it, counted as a signal that pages.
 */
@ControlPlaneTest
class SecuritySignalsTests {

    @Autowired
    SecurityLog security;

    @Autowired
    AuditTrail audit;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    MeterRegistry meters;

    private double count(String name, String kind) {
        var counter = meters.find(name).tag("kind", kind).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void everySecurityEventIsCountedByItsKind() {
        double before = count("security.events", "admin_code_failed");
        security.record(SecurityLog.Kind.ADMIN_CODE_FAILED, UUID.randomUUID());
        security.record(SecurityLog.Kind.ADMIN_CODE_FAILED, UUID.randomUUID());
        assertThat(count("security.events", "admin_code_failed")).isEqualTo(before + 2);
    }

    @Test
    void grantingAdminAccessIsASignalWhoeverGrantsIt() {
        double before = count("admin.insider.signal", "access_granted");
        transactions.executeWithoutResult(status -> {
            audit.record(new AuditTrail.Entry(
                    AuditTrail.Actor.operator("tester"),
                    "admin.grant",
                    "user",
                    UUID.randomUUID().toString(),
                    "a test grants it",
                    null,
                    null));
            audit.record(new AuditTrail.Entry(
                    AuditTrail.Actor.operator("tester"),
                    "admin.role_grant",
                    "user",
                    UUID.randomUUID().toString(),
                    "a test grants a role",
                    null,
                    null));
        });
        assertThat(count("admin.insider.signal", "access_granted")).isEqualTo(before + 2);
    }
}
