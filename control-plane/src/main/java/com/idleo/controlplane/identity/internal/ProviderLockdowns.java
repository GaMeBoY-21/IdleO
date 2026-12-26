package com.idleo.controlplane.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * Carries out a {@link ProviderLockdown} at the sign-in provider once the check that asked for it is committed (database
 * first, then the provider), and takes off there a password the person removed (ADR 0084). A call that fails leaves the
 * event unfinished, and it's tried again until it isn't.
 */
@Component
class ProviderLockdowns {

    private static final Logger log = LoggerFactory.getLogger(ProviderLockdowns.class);

    private final ProviderAccounts providers;
    private final Passwords passwords;

    ProviderLockdowns(ProviderAccounts providers, Passwords passwords) {
        this.providers = providers;
        this.passwords = passwords;
    }

    @ApplicationModuleListener
    void on(PasswordRemoved removed) {
        // Tried again late, it must not take off a password chosen since.
        if (passwords.set(removed.userId())) {
            return;
        }
        for (var account : providers.of(removed.userId())) {
            providers.lockDown(account, NumberChecks.EVERY_WAY, false);
        }
    }

    @ApplicationModuleListener
    void on(ProviderLockdown lockdown) {
        for (var account : providers.of(lockdown.userId())) {
            var removed = providers.lockDown(account, lockdown.keep(), lockdown.endSessions());
            log.info(
                    "Locked account {} down at the sign-in provider: took off {}{}",
                    lockdown.userId(),
                    removed.isEmpty() ? "nothing" : String.join(", ", removed),
                    lockdown.endSessions() ? ", and ended its sessions" : "");
        }
    }
}
