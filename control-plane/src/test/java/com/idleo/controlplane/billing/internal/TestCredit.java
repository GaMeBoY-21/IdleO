package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.identity.AuditTrail;
import java.util.UUID;
import org.springframework.context.ApplicationContext;

/** Free credit for tests in any package, granted the real way. */
public final class TestCredit {

    private TestCredit() {}

    /** {@code minorUnits} of the user's own currency: paise for nearly everyone here. */
    public static void grant(ApplicationContext context, UUID userId, long minorUnits) {
        context.getBean(CreditGrants.class)
                .grant(
                        userId,
                        minorUnits,
                        "Test credit",
                        "test-" + UUID.randomUUID(),
                        AuditTrail.Actor.operator("test-operator"));
    }
}
