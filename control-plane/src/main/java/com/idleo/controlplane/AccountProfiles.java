package com.idleo.controlplane;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** Each account's {@link AccountProfile}, which the identity module keeps. */
public interface AccountProfiles {

    /** The account's profile; India's for an id with no account. */
    AccountProfile of(UUID userId);

    /** The same of each of these accounts. */
    Map<UUID, AccountProfile> of(Collection<UUID> userIds);
}
