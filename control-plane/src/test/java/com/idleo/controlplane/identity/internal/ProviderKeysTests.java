package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;

/** The sign-in provider's keys through an outage of its key address (ADR 0072): sign-in goes on with the last keys. */
class ProviderKeysTests {

    private static final Duration FRESH = Duration.ofMillis(200);

    private final AtomicBoolean down = new AtomicBoolean();
    private final AtomicInteger fetches = new AtomicInteger();
    private final List<Duration> stale = new CopyOnWriteArrayList<>();
    private HttpServer provider;
    private RSAKey key;
    private String issuer;

    @BeforeEach
    void provider() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("one").generate();
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + provider.getAddress().getPort() + "/issuer";
        provider.createContext("/issuer/.well-known/openid-configuration", exchange -> {
            var body = ("{\"issuer\":\"" + issuer + "\",\"jwks_uri\":\"" + issuer + "/keys\","
                            + "\"id_token_signing_alg_values_supported\":[\"RS256\"]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        provider.createContext("/issuer/keys", exchange -> {
            fetches.incrementAndGet();
            if (down.get()) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            var body = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        provider.start();
    }

    @AfterEach
    void stop() {
        provider.stop(0);
    }

    @Test
    void signInGoesOnWithTheLastKeysWhileTheProviderIsDown() throws Exception {
        var decoder = ProviderKeys.decoder(issuer, FRESH, Duration.ofHours(1), stale::add);
        assertThat(decoder.decode(token()).getSubject()).isEqualTo("someone");

        down.set(true);
        int before = fetches.get();
        Thread.sleep(FRESH.toMillis() * 2);

        assertThat(decoder.decode(token()).getSubject()).isEqualTo("someone");
        assertThat(fetches.get())
                .as("the keys were asked for again, and the provider failed")
                .isGreaterThan(before);
        assertThat(stale)
                .as("each use of the last keys is heard of, with the time they have left")
                .isNotEmpty();
        assertThat(stale.getFirst()).isPositive().isLessThanOrEqualTo(Duration.ofHours(1));
    }

    @Test
    void withoutTheLastKeysAnOutageRefusesSignIn() throws Exception {
        var decoder = ProviderKeys.decoder(issuer, FRESH, Duration.ofMillis(1), stale::add);
        assertThat(decoder.decode(token()).getSubject()).isEqualTo("someone");

        down.set(true);
        Thread.sleep(FRESH.toMillis() * 2);

        assertThatThrownBy(() -> decoder.decode(token())).isInstanceOf(JwtException.class);
    }

    @Test
    void aKeyTheProviderAddsIsTakenOnceTheKeysAreFetchedAgain() throws Exception {
        var decoder = ProviderKeys.decoder(issuer, FRESH, Duration.ofHours(1), stale::add);
        assertThat(decoder.decode(token()).getSubject()).isEqualTo("someone");

        key = new RSAKeyGenerator(2048).keyID("two").generate();
        Thread.sleep(FRESH.toMillis() * 2);

        assertThat(decoder.decode(token()).getSubject()).isEqualTo("someone");
    }

    private String token() throws Exception {
        var claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("someone")
                .issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(3600)))
                .build();
        var jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
