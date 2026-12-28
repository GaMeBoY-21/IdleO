package com.idleo.controlplane.identity;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The scope an API key needs for this call (ADR 0088); a browser's sign-in needs none. Every {@code /v1} handler has this,
 * {@link OpenToAnyKey} or {@link BrowserSignInOnly}, or needs no sign-in at all: the control plane doesn't start
 * otherwise.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface NeedsKeyScope {
    KeyScope value();
}
