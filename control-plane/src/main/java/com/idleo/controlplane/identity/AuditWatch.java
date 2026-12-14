package com.idleo.controlplane.identity;

import java.util.UUID;

/**
 * What the audit and access logs tell as they write, in the writer's transaction: the admin side's insider-risk signals
 * (ADR 0051). An interface, so the logs, which stay with sign-in, name nothing of the admin side (ADR 0073).
 */
public interface AuditWatch {

    /** One audited act was recorded. */
    void observed(AuditTrail.Entry entry);

    /** This admin read one more field whole. */
    void revealed(UUID admin);
}
