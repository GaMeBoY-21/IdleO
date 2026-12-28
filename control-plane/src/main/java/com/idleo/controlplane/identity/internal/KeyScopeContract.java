package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.identity.OpenToAnyKey;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * What an API key needs for each operation, in the contract as {@code x-key-scope} (ADR 0088): a scope, {@code any} for a call
 * every key may make, or {@code never} for one no key may. Without it, the operation needs no sign-in, or is the console's.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
class KeyScopeContract {

    static final String EXTENSION = "x-key-scope";

    @Bean
    OperationCustomizer keyScopes() {
        return (operation, handler) -> {
            var needs = handler.getMethodAnnotation(NeedsKeyScope.class);
            if (needs != null) {
                operation.addExtension(EXTENSION, needs.value().code());
            } else if (handler.hasMethodAnnotation(OpenToAnyKey.class)) {
                operation.addExtension(EXTENSION, "any");
            } else if (handler.hasMethodAnnotation(BrowserSignInOnly.class)) {
                operation.addExtension(EXTENSION, "never");
            }
            return operation;
        };
    }
}
