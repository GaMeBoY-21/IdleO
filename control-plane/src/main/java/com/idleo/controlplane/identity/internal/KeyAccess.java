package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.identity.KeyScope;
import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What an API key was made able to do (ADR 0088): one of the two named sets there have been from the start, or scopes of its own.
 *
 * @param scopes every scope of the set; a {@code read} key has them all and may only read with them
 */
record KeyAccess(Kind kind, Set<KeyScope> scopes) implements Serializable {

    enum Kind {
        READ,
        FULL,
        CUSTOM;

        String dbValue() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Kind fromDb(String value) {
            return valueOf(value.toUpperCase(Locale.ROOT));
        }
    }

    static final KeyAccess READ = new KeyAccess(Kind.READ, KeyScope.FULL);
    static final KeyAccess FULL = new KeyAccess(Kind.FULL, KeyScope.FULL);

    KeyAccess {
        scopes = Set.copyOf(scopes);
    }

    static KeyAccess of(Collection<KeyScope> scopes) {
        return new KeyAccess(Kind.CUSTOM, Set.copyOf(scopes));
    }

    /** From its two columns; a scope this release doesn't know is left out, so it gives nothing. */
    static KeyAccess fromDb(String kind, List<String> scopes) {
        return switch (Kind.fromDb(kind)) {
            case READ -> READ;
            case FULL -> FULL;
            case CUSTOM ->
                of(scopes.stream().flatMap(scope -> KeyScope.of(scope).stream()).collect(Collectors.toSet()));
        };
    }

    boolean readOnly() {
        return kind == Kind.READ;
    }

    boolean has(KeyScope scope) {
        return scopes.contains(scope);
    }

    /** Its scopes in their own order, as the contract writes them. */
    List<String> codes() {
        return scopes.stream().sorted().map(KeyScope::code).toList();
    }
}
