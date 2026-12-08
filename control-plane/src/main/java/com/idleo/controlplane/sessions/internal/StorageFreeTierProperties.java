package com.idleo.controlplane.sessions.internal;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * What a development stack may use of a real bucket (docs/runbooks/real-services.md). Unset everywhere but the {@code real}
 * profile: the prod profile refuses it, and every other profile refuses a real bucket without it (ProductionSettingsGuard).
 *
 * @param maxStored above this no upload or session is taken, and running sessions are stopped; unset, nothing is counted
 * @param warnStored from here the log and the console warn
 * @param classAPerDay the writes and lists a day (UTC) may have, ours, the browser's and the agents' together
 */
@ConfigurationProperties("sessions.storage.free-tier")
record StorageFreeTierProperties(
        @Nullable DataSize maxStored,
        @DefaultValue("7000000000B") DataSize warnStored,
        @DefaultValue("25000") long classAPerDay) {}
