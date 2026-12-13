package com.idleo.controlplane.identity;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * How accounts appear to each other (ADR 0077): as their username, never a name, an email, a number or an id. For the
 * modules that show one person to another, such as messages between a renter and a host. There is no lookup the other
 * way: a username finds nobody.
 */
public interface Usernames {

    /**
     * How one account appears now.
     *
     * @param username the name it holds, lowercase; null while it's choosing one or once it's deleted
     * @param deleted whether the account was deleted: shown as "Deleted account"
     */
    record Shown(UUID account, @Nullable String username, boolean deleted) {}

    /** Each of these accounts as others see it; an id that was never an account shows as deleted. */
    Map<UUID, Shown> shown(Collection<UUID> accounts);
}
