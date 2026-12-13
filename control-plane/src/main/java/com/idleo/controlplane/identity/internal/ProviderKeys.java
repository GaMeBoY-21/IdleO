package com.idleo.controlplane.identity.internal;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.jwk.source.OutageTolerantJWKSetSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import java.net.MalformedURLException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestTemplate;

/**
 * A sign-in provider's public keys (ADR 0072): found through OIDC discovery ({@code <issuer>/.well-known/openid-configuration}),
 * fetched again every {@link #FRESH}, so a key the provider adds is taken within minutes, and kept for {@link #THROUGH_AN_OUTAGE}
 * after the last fetch that worked. While the provider's key address is down or slow, sign-in goes on with the keys it gave
 * last; a fetch that fails is tried once more first. Never waiting long: 2 s to connect, 5 s to answer.
 */
final class ProviderKeys {

    /** How long a fetched key set is used before it's fetched again. */
    static final Duration FRESH = Duration.ofMinutes(5);
    /** How long the last key set that was fetched is used while fetching fails: a day, well past an ID token's hour. */
    static final Duration THROUGH_AN_OUTAGE = Duration.ofHours(24);

    private static final int CONNECT_MILLIS = 2_000;
    private static final int READ_MILLIS = 5_000;
    private static final int MOST_BYTES = 512 * 1024;

    private ProviderKeys() {}

    /**
     * A decoder for the issuer's tokens, its keys as above; the caller adds the claims' checks. {@code stale} hears of each
     * time the last keys are used because fetching them failed, with how long they may still be used.
     */
    static NimbusJwtDecoder decoder(
            String issuerUri, Duration fresh, Duration throughAnOutage, Consumer<Duration> stale) {
        var discovery = discover(issuerUri);
        var builder = NimbusJwtDecoder.withJwkSource(keys(discovery.jwksUri(), fresh, throughAnOutage, stale));
        builder.jwsAlgorithms(algorithms -> {
            algorithms.clear();
            discovery.algorithms().forEach(name -> algorithms.add(SignatureAlgorithm.from(name)));
        });
        return builder.build();
    }

    static JWKSource<SecurityContext> keys(
            URI jwksUri, Duration fresh, Duration throughAnOutage, Consumer<Duration> stale) {
        try {
            return JWKSourceBuilder.<SecurityContext>create(
                            jwksUri.toURL(), new DefaultResourceRetriever(CONNECT_MILLIS, READ_MILLIS, MOST_BYTES))
                    // Fetched again a little before it's due (30 s, or a quarter of its life), waiting at most 7 s for
                    // that.
                    .cache(fresh.toMillis(), Math.min(READ_MILLIS + CONNECT_MILLIS, fresh.toMillis() / 4))
                    .refreshAheadCache(Math.min(30_000, fresh.toMillis() / 4), false)
                    // A token with a key it doesn't know asks for the keys again, at most every 30 s (or half a fresh
                    // set's life).
                    .rateLimited(Math.min(30_000, fresh.toMillis() / 2))
                    .retrying(true)
                    .outageTolerant(throughAnOutage.toMillis(), event -> {
                        if (event instanceof OutageTolerantJWKSetSource.OutageEvent<?> outage) {
                            stale.accept(Duration.ofMillis(outage.getRemainingTime()));
                        }
                    })
                    .build();
        } catch (MalformedURLException e) {
            throw new IllegalStateException("The sign-in provider's key address isn't a URL: " + jwksUri, e);
        }
    }

    private record Discovery(URI jwksUri, List<String> algorithms) {}

    /** The issuer's own description of itself, which must name the same issuer. */
    private static Discovery discover(String issuerUri) {
        var requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(CONNECT_MILLIS);
        requests.setReadTimeout(READ_MILLIS);
        Map<String, Object> said = new RestTemplate(requests)
                .exchange(
                        issuerUri.replaceAll("/$", "") + "/.well-known/openid-configuration",
                        org.springframework.http.HttpMethod.GET,
                        null,
                        new ParameterizedTypeReference<Map<String, Object>>() {})
                .getBody();
        if (said == null || !issuerUri.equals(said.get("issuer")) || !(said.get("jwks_uri") instanceof String jwks)) {
            throw new IllegalStateException(
                    "The sign-in provider at " + issuerUri + " doesn't describe itself as that issuer");
        }
        var algorithms = said.get("id_token_signing_alg_values_supported") instanceof List<?> named
                ? named.stream()
                        .map(String::valueOf)
                        .filter(name -> SignatureAlgorithm.from(name) != null)
                        .toList()
                : List.<String>of();
        return new Discovery(URI.create(jwks), algorithms.isEmpty() ? List.of("RS256") : algorithms);
    }
}
