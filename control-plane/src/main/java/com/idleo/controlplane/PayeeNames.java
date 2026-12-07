package com.idleo.controlplane;

import java.util.List;
import java.util.UUID;

/**
 * The names of the people a module pays (ADR 0066), for screening everyone again when a sanctions list changes. A bean in
 * each module that keeps one.
 */
public interface PayeeNames {

    record Payee(UUID userId, String name) {}

    /** Up to {@code limit} payees after {@code after} by user id, in order; null starts at the first. */
    List<Payee> after(@org.jspecify.annotations.Nullable UUID after, int limit);
}
