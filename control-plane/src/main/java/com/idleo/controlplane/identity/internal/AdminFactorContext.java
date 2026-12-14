package com.idleo.controlplane.identity.internal;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * When this request's admin session last gave a factor (ADR 0051): set as the session is checked, read by the step-up
 * check. Only the admin side reads it, so it isn't in the kernel with the rest of the request's context.
 */
final class AdminFactorContext {

    private static final String FACTOR_AT = AdminFactorContext.class.getName() + ".factorAt";

    private AdminFactorContext() {}

    private static @Nullable ServletRequestAttributes current() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? attributes
                : null;
    }

    static void factorAt(@Nullable Instant at) {
        var attributes = current();
        if (attributes != null && at != null) {
            attributes.setAttribute(FACTOR_AT, at, RequestAttributes.SCOPE_REQUEST);
        }
    }

    static @Nullable Instant factorAt() {
        var attributes = current();
        return attributes != null
                        && attributes.getAttribute(FACTOR_AT, RequestAttributes.SCOPE_REQUEST) instanceof Instant at
                ? at
                : null;
    }
}
