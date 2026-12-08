package com.idleo.controlplane;

import java.time.ZoneId;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Each account's {@link AccountProfile}, which the identity module keeps. */
public interface AccountProfiles {

    /** The account's profile; India's for an id with no account. */
    AccountProfile of(UUID userId);

    /** Every time zone an account is in. */
    Set<ZoneId> zones();

    /** The same of each of these accounts. */
    Map<UUID, AccountProfile> of(Collection<UUID> userIds);
}
