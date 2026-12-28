package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.CurrentUser;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Checks a bearer value that is an API key (ADR 0025). An unknown or revoked key, or one past its end date, is a 401, like a bad token; a
 * suspended owner's key is refused as their token is, and a waiting owner's key is limited as their token is.
 */
@Component
class ApiKeyAuthentication implements AuthenticationManager {

    private final ApiKeyStore keys;
    private final RequestCountry country;

    ApiKeyAuthentication(ApiKeyStore keys, RequestCountry country) {
        this.country = country;
        this.keys = keys;
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        var bearer = ((BearerTokenAuthenticationToken) authentication).getToken();
        var use = keys.use(bearer, country.current())
                .orElseThrow(() -> new InvalidBearerTokenException("unknown, revoked or expired API key"));
        var user = new CurrentUser(use.userId());
        var credential = new IdentityAuthenticationToken.KeyCredential(use.keyId(), use.access(), use.perMonth());
        return switch (use.userStatus()) {
            case SUSPENDED, BANNED, ERASED ->
                IdentityAuthenticationToken.denied(Problem.ACCOUNT_SUSPENDED, SignInAuthenticationConverter.SUSPENDED);
            case WAITING -> IdentityAuthenticationToken.withKey(user, true, credential);
            case ACTIVE -> IdentityAuthenticationToken.withKey(user, false, credential);
        };
    }
}
