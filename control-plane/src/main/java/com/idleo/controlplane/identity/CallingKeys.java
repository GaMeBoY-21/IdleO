package com.idleo.controlplane.identity;

import com.idleo.controlplane.Money;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;

/** The API key a request was made with, for the modules that hold its limits (ADR 0088). */
public interface CallingKeys {

    /** @param perMonth the most its sessions may cost in a calendar month; null for no limit */
    record CallingKey(UUID id, @Nullable Money perMonth) {}

    /** Empty for a browser's sign-in. */
    Optional<CallingKey> of(@Nullable Authentication authentication);

    /** Whether the key still opens the account: false once it's revoked or past its end date. */
    boolean alive(UUID keyId);
}
