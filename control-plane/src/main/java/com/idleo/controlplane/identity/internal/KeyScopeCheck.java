package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.SignedOutCalls;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.identity.OpenToAnyKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Deny by default for API keys (ADR 0088): the control plane doesn't start if a {@code /v1} endpoint doesn't say, once, what
 * a key needs to call it, unless nobody needs to sign in for it.
 */
@Component
@ConditionalOnWebApplication
class KeyScopeCheck implements SmartInitializingSingleton {

    static final String PREFIX = "/v1/";

    private final RequestMappingHandlerMapping mappings;
    private final SignedOutCalls signedOut;

    KeyScopeCheck(
            @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings,
            SignedOutCalls signedOut) {
        this.mappings = mappings;
        this.signedOut = signedOut;
    }

    @Override
    public void afterSingletonsInstantiated() {
        var undeclared = undeclared(mappings.getHandlerMethods(), signedOut);
        if (!undeclared.isEmpty()) {
            throw new IllegalStateException("endpoints that don't say once what an API key needs: " + undeclared);
        }
    }

    /** Every endpoint without exactly one of the three marks, but those that take no credential. */
    static List<String> undeclared(Map<RequestMappingInfo, HandlerMethod> handlers, SignedOutCalls signedOut) {
        var found = new ArrayList<String>();
        handlers.forEach((info, handler) -> {
            var marks = Stream.of(NeedsKeyScope.class, OpenToAnyKey.class, BrowserSignInOnly.class)
                    .filter(handler::hasMethodAnnotation)
                    .count();
            for (var pattern : info.getPatternValues()) {
                for (var method : info.getMethodsCondition().getMethods()) {
                    var free = marks == 0 && signedOut.needsNoOne(method.asHttpMethod(), pattern);
                    if (pattern.startsWith(PREFIX) && marks != 1 && !free) {
                        found.add(method + " " + pattern);
                    }
                }
            }
        });
        found.sort(null);
        return found;
    }
}
