package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.identity.OpenToAnyKey;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.web.method.HandlerMethod;

/**
 * What an API key may not do (ADR 0025, ADR 0088), in one place, decided by the handler a request reached after routing,
 * never by how its path is spelt:
 *
 * <ul>
 *   <li>{@link BrowserSignInOnly}: no key, whatever its scopes. Anything that makes a credential or lets one in, moves an
 *       owner's machine or money, or is about the person rather than their work.
 *   <li>{@link NeedsKeyScope}: a key with that scope. A {@code read} key has every scope and may only read with them.
 *   <li>{@link OpenToAnyKey}: any key.
 *   <li>{@link KeysOwnId}: a key made with scopes of its own may name only itself here.
 * </ul>
 *
 * <p>It fails closed: a handler with none of these is refused unless it needs no sign-in at all, and a request that reaches
 * no handler method (an unknown path, a static resource) may only read.
 */
final class KeyRules {

    static final String BROWSER_ONLY = "Sign in to the web app with your browser to do this; an API key can't.";
    static final String READ_ONLY = "This API key can only read. Use a full key, or the web app.";

    private KeyRules() {}

    /**
     * Why a request made with this key is refused, or empty when it may go ahead. {@code handler} is the handler method
     * the request was routed to, or null when it reached none; {@code pathVariables} are the route's, decoded; {@code
     * signedOut} whether the route needs no sign-in, so a key adds nothing.
     */
    static Optional<IdentityAuthenticationToken.Denial> refusal(
            String method,
            @Nullable HandlerMethod handler,
            Map<String, String> pathVariables,
            boolean signedOut,
            IdentityAuthenticationToken.KeyCredential key) {
        var reads = method.equals("GET") || method.equals("HEAD");
        if (handler == null) {
            return reads ? Optional.empty() : Optional.of(browserOnly());
        }
        if (handler.hasMethodAnnotation(BrowserSignInOnly.class)) {
            return Optional.of(browserOnly());
        }
        var needs = handler.getMethodAnnotation(NeedsKeyScope.class);
        if (needs == null && !handler.hasMethodAnnotation(OpenToAnyKey.class)) {
            return signedOut ? Optional.empty() : Optional.of(browserOnly());
        }
        var access = key.access();
        var itself = namesItself(handler, pathVariables, key);
        if (access.readOnly() && !reads && !itself) {
            return Optional.of(new IdentityAuthenticationToken.Denial(Problem.API_KEY_READ_ONLY, READ_ONLY));
        }
        if (needs != null && !access.has(needs.value())) {
            return Optional.of(new IdentityAuthenticationToken.Denial(Problem.API_KEY_SCOPE, lacks(needs.value())));
        }
        if (access.kind() == KeyAccess.Kind.CUSTOM && handler.hasMethodAnnotation(KeysOwnId.class) && !itself) {
            return Optional.of(browserOnly());
        }
        return Optional.empty();
    }

    static String lacks(KeyScope scope) {
        return "This API key wasn't given " + scope.code() + ". Make one that has it on Account, in the web app.";
    }

    private static IdentityAuthenticationToken.Denial browserOnly() {
        return new IdentityAuthenticationToken.Denial(Problem.BROWSER_SIGN_IN_REQUIRED, BROWSER_ONLY);
    }

    private static boolean namesItself(
            HandlerMethod handler, Map<String, String> pathVariables, IdentityAuthenticationToken.KeyCredential key) {
        var own = handler.getMethodAnnotation(KeysOwnId.class);
        if (own == null) {
            return false;
        }
        var id = pathVariables.get(own.value());
        return id != null && id.equalsIgnoreCase(key.keyId().toString());
    }
}
