package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.IdTokenClock;
import com.idleo.controlplane.identity.SignInProofs;
import com.nimbusds.jwt.JWTParser;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.authentication.JwtIssuerAuthenticationManagerResolver;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * One decoder per trusted issuer, each with its own audience check. Spring's {@code
 * JwtIssuerAuthenticationManagerResolver.fromTrustedIssuers(...)} would check the issuer but not the
 * audience, so a token minted for another project on the same issuer would pass. An unknown issuer
 * gets no decoder and is rejected.
 *
 * <p>Each decoder finds the issuer's signing keys through standard OIDC discovery ({@code
 * <issuer>/.well-known/openid-configuration}), lazily on first use, so startup never waits on the
 * provider. No provider SDK is involved.
 */
@Component
@EnableConfigurationProperties(IdentityProperties.class)
class IdTokenAuthentication implements SignInProofs {

    private final JwtIssuerAuthenticationManagerResolver resolver;
    private final Map<String, JwtDecoder> decoders;
    private final JdbcClient jdbc;
    private final Clock clock;

    IdTokenAuthentication(
            IdentityProperties properties,
            SignInAuthenticationConverter converter,
            IdTokenClock tokenClock,
            JdbcClient jdbc) {
        this.clock = tokenClock.clock();
        this.jdbc = jdbc;
        this.decoders = properties.issuers().stream()
                .collect(Collectors.toUnmodifiableMap(
                        IdentityProperties.Issuer::issuerUri, issuer -> decoder(issuer, clock)));
        Map<String, AuthenticationManager> managers = decoders.entrySet().stream()
                .collect(
                        Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> manager(entry.getValue(), converter)));
        this.resolver = new JwtIssuerAuthenticationManagerResolver(managers::get);
    }

    @Override
    public Optional<UUID> accountOf(String idToken, Duration within) {
        Jwt token;
        try {
            var issuer = JWTParser.parse(idToken).getJWTClaimsSet().getIssuer();
            var decoder = issuer == null ? null : decoders.get(issuer);
            if (decoder == null) {
                return Optional.empty();
            }
            token = decoder.decode(idToken);
        } catch (java.text.ParseException | JwtException invalid) {
            return Optional.empty();
        }
        var signedIn = SignInAuthenticationConverter.authTime(token);
        if (signedIn == null || signedIn.isBefore(Instant.now(clock).minus(within))) {
            return Optional.empty();
        }
        return jdbc.sql("""
                        select u.id from identity.external_identities e join identity.users u on u.id = e.user_id
                        where e.issuer = :issuer and e.subject = :subject and u.status in ('waiting', 'active')
                          and (u.tokens_valid_after is null or u.tokens_valid_after <= :signedIn)
                        """)
                .param("issuer", token.getClaimAsString("iss"))
                .param("subject", token.getSubject())
                .param("signedIn", java.sql.Timestamp.from(signedIn))
                .query(UUID.class)
                .optional();
    }

    AuthenticationManagerResolver<HttpServletRequest> resolver() {
        return resolver;
    }

    private static JwtDecoder decoder(IdentityProperties.Issuer issuer, Clock clock) {
        return new SupplierJwtDecoder(() -> {
            var nimbus = NimbusJwtDecoder.withIssuerLocation(issuer.issuerUri())
                    .restOperations(keys())
                    .build();
            nimbus.setJwtValidator(IdTokenValidators.forIssuer(issuer.issuerUri(), issuer.audience(), clock));
            return nimbus;
        });
    }

    private static AuthenticationManager manager(JwtDecoder decoder, SignInAuthenticationConverter converter) {
        var provider = new JwtAuthenticationProvider(decoder);
        provider.setJwtAuthenticationConverter(converter);
        return new ProviderManager(provider);
    }

    /** Fetches the provider's public keys, on a request's own thread when they're due: never waiting long for them. */
    private static RestTemplate keys() {
        var requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(Duration.ofSeconds(2));
        requests.setReadTimeout(Duration.ofSeconds(5));
        return new RestTemplate(requests);
    }
}
