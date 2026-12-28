package com.idleo.controlplane.identity.internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks revoking a key, when the route's path variable {@link #value()} is a key's id: every key may give itself up, a {@code read}
 * one too, its one write (ADR 0025); only a {@code full} key may revoke another, as it always could (ADR 0088).
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface KeysOwnId {
    /** The path variable that holds the key's id. */
    String value();
}
