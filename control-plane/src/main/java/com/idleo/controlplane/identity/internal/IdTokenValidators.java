package com.idleo.controlplane.identity.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;

/**
 * The checks every ID token passes after its signature, per Google's rules for third-party
 * verification (ADR 0009), which any OIDC provider also meets, and the sign-in providers we accept (ADR 0068). A
 * provider move's new issuer maps its own claim to these when the move is built (ADR 0009's exit plan).
 */
final class IdTokenValidators {

    static final Duration CLOCK_SKEW = Duration.ofSeconds(60);

    private IdTokenValidators() {}

    static OAuth2TokenValidator<Jwt> forIssuer(String issuer, String audience, Clock clock) {
        var timestamps = new JwtTimestampValidator(CLOCK_SKEW);
        timestamps.setClock(clock);
        timestamps.setAllowEmptyExpiryClaim(false);
        return new DelegatingOAuth2TokenValidator<>(List.of(
                timestamps,
                new JwtIssuerValidator(issuer),
                new JwtClaimValidator<List<String>>(JwtClaimNames.AUD, aud -> aud != null && aud.contains(audience)),
                new JwtClaimValidator<Instant>(JwtClaimNames.IAT, iat -> iat != null && notInTheFuture(iat, clock)),
                new JwtClaimValidator<String>(JwtClaimNames.SUB, sub -> sub != null && !sub.isBlank()),
                optionalAuthTime(clock),
                enabledProvider()));
    }

    /**
     * Only the sign-in providers we turned on (ADR 0068, {@link WaysIn#PROVIDERS}): an anonymous sign-in, a custom
     * token or any provider switched on by mistake is refused like a bad token, before it can reach an account.
     */
    private static OAuth2TokenValidator<Jwt> enabledProvider() {
        return token -> WaysIn.PROVIDERS.contains(WaysIn.provider(token))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error(
                        OAuth2ErrorCodes.INVALID_TOKEN, "The token's sign-in provider is not one we accept", null));
    }

    /**
     * {@code auth_time} is optional (Google and most providers send it); if present, not in the future. Not a
     * {@code JwtClaimValidator}: since Spring Security 7 that fails a missing claim.
     */
    private static OAuth2TokenValidator<Jwt> optionalAuthTime(Clock clock) {
        return token -> {
            Object authTime = token.getClaim("auth_time");
            return authTime == null || authTimeNotInTheFuture(authTime, clock)
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(
                            new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, "The auth_time claim is not valid", null));
        };
    }

    private static boolean notInTheFuture(Instant instant, Clock clock) {
        return !instant.isAfter(Instant.now(clock).plus(CLOCK_SKEW));
    }

    private static boolean authTimeNotInTheFuture(Object authTime, Clock clock) {
        var instant = authTime(authTime);
        return instant != null && notInTheFuture(instant, clock);
    }

    /**
     * The {@code auth_time} claim as a time, or null when it isn't one: Identity Platform sends a number of seconds,
     * the development sign-in server a string of digits (control-plane/local-sign-in.json).
     */
    static @Nullable Instant authTime(@Nullable Object claim) {
        return switch (claim) {
            case Number seconds -> Instant.ofEpochSecond(seconds.longValue());
            case Instant instant -> instant;
            case String digits
            when EPOCH_SECONDS.matcher(digits).matches() -> Instant.ofEpochSecond(Long.parseLong(digits));
            case null, default -> null;
        };
    }

    private static final Pattern EPOCH_SECONDS = Pattern.compile("[0-9]{1,12}");
}
