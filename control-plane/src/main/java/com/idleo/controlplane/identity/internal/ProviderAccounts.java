package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.OutsideService;
import com.idleo.controlplane.OutsideServices;
import com.idleo.controlplane.identity.SignInAccounts;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The person's accounts at the sign-in provider (ADR 0037). An Identity Platform account (its issuer {@code
 * https://securetoken.google.com/<project>}) is deleted through Google's Identity Toolkit admin API ({@code
 * accounts:delete}), with an access token for the service account in {@code identity.provider-admin.credentials}
 * ({@code IDENTITY_PROVIDER_ADMIN_CREDENTIALS}: the service account's JSON key, or {@code file:} and its path), signed
 * here (RFC 7523), so no Google library is needed. The prod profile refuses to start without it. Any other issuer is the
 * development sign-in server's, which has nothing to delete: the call is recorded and logged.
 *
 * <p>The same key locks an account down at the provider when a recycled number is checked (ADR 0068, {@link #lockDown}):
 * {@code accounts:lookup} reads its ways in, {@code accounts:update} takes some off and ends its sessions. It makes a sign-in
 * link's code without sending it ({@code accounts:sendOobCode}, ADR 0084), which Google allows 20,000 times a day, and
 * takes an address off an account that never proved it.
 */
@Component
@EnableConfigurationProperties(ProviderAccounts.Settings.class)
class ProviderAccounts implements SignInAccounts {

    static final String GOOGLE_ISSUER = "https://securetoken.google.com/";
    private static final String SCOPE = "https://www.googleapis.com/auth/identitytoolkit";
    private static final Logger log = LoggerFactory.getLogger(ProviderAccounts.class);

    /**
     * @param credentials the service account's JSON key, or {@code file:} and a path to it; empty where nothing is
     *     deleted at a real provider
     * @param apiUrl Identity Toolkit's address (a test's stand-in in tests)
     */
    @ConfigurationProperties("identity.provider-admin")
    record Settings(
            @DefaultValue("") String credentials,

            @DefaultValue("https://identitytoolkit.googleapis.com")
            URI apiUrl) {}

    private final JdbcClient jdbc;
    private final OutsideService service;
    private final Settings settings;
    private final Clock clock;
    private final JsonMapper json;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final List<ProviderAccount> recorded = new CopyOnWriteArrayList<>();
    private final List<Lockdown> lockdowns = new CopyOnWriteArrayList<>();
    private final String issuer;
    private final String finishUrl;

    /** The provider says this isn't an address it can sign in. */
    static final class AddressRefused extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /** A lockdown asked of the development sign-in server, recorded for tests. */
    record Lockdown(ProviderAccount account, Set<String> keep, boolean endSessions) {}

    ProviderAccounts(
            JdbcClient jdbc,
            Settings settings,
            IdentityProperties identity,
            Clock clock,
            JsonMapper json,
            OutsideServices outside) {
        // People wait for these: a code by email takes two calls.
        this.service = outside.service("sign-in-provider", 6);
        // During a provider move the first issuer is the one the app signs in with.
        this.issuer = identity.issuers().getFirst().issuerUri();
        this.finishUrl = identity.webAppUrl().toString().replaceAll("/+$", "") + "/sign-in/finish/";
        this.jdbc = jdbc;
        this.settings = settings;
        this.clock = clock;
        this.json = json;
    }

    @Override
    public List<ProviderAccount> of(UUID userId) {
        return jdbc.sql("select issuer, subject from identity.external_identities where user_id = :user order by id")
                .param("user", userId)
                .query((rs, n) -> new ProviderAccount(rs.getString(1), rs.getString(2)))
                .list();
    }

    @Override
    public void delete(ProviderAccount account) {
        if (!account.issuer().startsWith(GOOGLE_ISSUER)) {
            recorded.add(account);
            log.info("Deleted a development sign-in account (recorded only; that server keeps no accounts)");
            return;
        }
        var project = account.issuer().substring(GOOGLE_ISSUER.length());
        try {
            var response = post(project, "accounts:delete", Map.of("localId", account.subject()), accessToken());
            if (response.statusCode() == 200 || response.body().contains("USER_NOT_FOUND")) {
                return;
            }
            throw new IllegalStateException("the provider refused to delete the account: " + response.statusCode());
        } catch (IOException e) {
            throw new IllegalStateException("the provider couldn't be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    /** The development calls, for tests. */
    List<ProviderAccount> recorded() {
        return List.copyOf(recorded);
    }

    /** The development server's lockdowns, for tests. */
    List<Lockdown> lockdowns() {
        return List.copyOf(lockdowns);
    }

    /**
     * Takes every way in off the provider's user but {@code keep} (the provider's own ids: {@code google.com},
     * {@code password} for the email, {@code phone}), and always its password, if it has one (ADR 0084); a way kept by email
     * is by its codes. With {@code endSessions} ends every session it has there: its refresh tokens, and the ID tokens it was
     * given, which the provider then refuses for linking a way in or changing the email (ADR 0068). The ways it took off;
     * none for a user already gone.
     */
    Set<String> lockDown(ProviderAccount account, Set<String> keep, boolean endSessions) {
        if (!account.issuer().startsWith(GOOGLE_ISSUER)) {
            lockdowns.add(new Lockdown(account, Set.copyOf(keep), endSessions));
            log.info("Locked down a development sign-in account (recorded only; that server keeps no ways in)");
            return Set.of();
        }
        var project = account.issuer().substring(GOOGLE_ISSUER.length());
        try {
            var token = accessToken();
            var found = post(project, "accounts:lookup", Map.of("localId", List.of(account.subject())), token);
            if (found.statusCode() != 200) {
                throw new IllegalStateException("the provider didn't say what the account has: " + found.statusCode());
            }
            var users = json.readTree(found.body()).get("users");
            if (users == null || users.isEmpty()) {
                return Set.of();
            }
            var user = users.get(0);
            var present = new TreeSet<String>();
            var linked = user.get("providerUserInfo");
            for (int i = 0; linked != null && i < linked.size(); i++) {
                present.add(linked.get(i).get("providerId").asString());
            }
            if (user.hasNonNull("phoneNumber")) {
                present.add(WaysIn.PHONE);
            }
            present.removeAll(keep);
            var password = user.hasNonNull("passwordHash");
            if (present.isEmpty() && !password && !endSessions) {
                return Set.of();
            }
            var update = new LinkedHashMap<String, Object>();
            update.put("localId", account.subject());
            if (!present.isEmpty()) {
                update.put("deleteProvider", List.copyOf(present));
            }
            if (password && !present.contains(WaysIn.EMAIL)) {
                update.put("deleteAttribute", List.of("PASSWORD"));
            }
            if (endSessions) {
                update.put("validSince", String.valueOf(Instant.now(clock).getEpochSecond()));
            }
            var updated = post(project, "accounts:update", update, token);
            if (updated.statusCode() != 200 && !updated.body().contains("USER_NOT_FOUND")) {
                throw new IllegalStateException(
                        "the provider refused to lock the account down: " + updated.statusCode());
            }
            return Set.copyOf(present);
        } catch (IOException e) {
            throw new IllegalStateException("the provider couldn't be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    /**
     * The code inside a sign-in link for {@code email}, made and not sent: whoever finishes with it is signed in as that
     * address, so it's a secret until they have proved it's theirs. The development sign-in server makes no links and signs
     * in whoever the browser says, so its code is only a name for this try.
     */
    String emailLinkCode(String email) {
        if (!issuer.startsWith(GOOGLE_ISSUER)) {
            return "local-" + UUID.randomUUID();
        }
        try {
            var made = post(
                    issuer.substring(GOOGLE_ISSUER.length()),
                    "accounts:sendOobCode",
                    Map.of(
                            "requestType",
                            "EMAIL_SIGNIN",
                            "email",
                            email,
                            "returnOobLink",
                            true,
                            "canHandleCodeInApp",
                            true,
                            "continueUrl",
                            finishUrl),
                    accessToken());
            if (made.statusCode() == 400 && made.body().contains("INVALID_EMAIL")) {
                throw new AddressRefused();
            }
            if (made.statusCode() != 200) {
                throw new IllegalStateException("the provider made no sign-in link: " + made.statusCode());
            }
            var link = json.readTree(made.body()).get("oobLink").asString();
            for (var part : link.substring(link.indexOf('?') + 1).split("&")) {
                if (part.startsWith("oobCode=")) {
                    return URLDecoder.decode(part.substring("oobCode=".length()), StandardCharsets.UTF_8);
                }
            }
            throw new IllegalStateException("the provider's sign-in link has no code");
        } catch (IOException e) {
            throw new IllegalStateException("the provider couldn't be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    /**
     * Takes {@code email} and any password off a provider account that has the address without having proved it (ADR 0084).
     * Anyone can make one there directly, for anyone's address, and link ways of their own to it; left alone, the address's
     * real owner would sign in to that same account, with the stranger's ways still on it. An account that proved its
     * address, and an address with no account, are left as they are.
     */
    void releaseUnproved(String email) {
        if (!issuer.startsWith(GOOGLE_ISSUER)) {
            return;
        }
        var project = issuer.substring(GOOGLE_ISSUER.length());
        try {
            var token = accessToken();
            var found = post(project, "accounts:lookup", Map.of("email", List.of(email)), token);
            if (found.statusCode() != 200) {
                throw new IllegalStateException("the provider didn't say who has the address: " + found.statusCode());
            }
            var users = json.readTree(found.body()).get("users");
            for (int i = 0; users != null && i < users.size(); i++) {
                var user = users.get(i);
                if (user.path("emailVerified").asBoolean(false)) {
                    continue;
                }
                var updated = post(
                        project,
                        "accounts:update",
                        Map.of(
                                "localId",
                                user.get("localId").asString(),
                                "deleteAttribute",
                                List.of("EMAIL", "PASSWORD")),
                        token);
                if (updated.statusCode() != 200 && !updated.body().contains("USER_NOT_FOUND")) {
                    throw new IllegalStateException("the provider kept an unproved address: " + updated.statusCode());
                }
                log.info("Took an address off a provider account that had never proved it, before its owner signed in");
            }
        } catch (IOException e) {
            throw new IllegalStateException("the provider couldn't be reached", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private HttpResponse<String> post(String project, String method, Map<String, ?> body, String token)
            throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(settings.apiUrl().resolve("/v1/projects/" + project + "/" + method))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build());
    }

    private HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        return service.call(
                () -> OutsideService.send(http, request, HttpResponse.BodyHandlers.ofString()),
                answer -> answer.statusCode() >= 500);
    }

    private String accessToken() throws IOException, InterruptedException {
        var key = serviceAccount();
        var now = Instant.now(clock);
        var assertion = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyId()).build(),
                new JWTClaimsSet.Builder()
                        .issuer(key.clientEmail())
                        .audience(key.tokenUri())
                        .claim("scope", SCOPE)
                        .issueTime(Date.from(now))
                        .expirationTime(Date.from(now.plusSeconds(600)))
                        .build());
        try {
            assertion.sign(new RSASSASigner(key.privateKey()));
        } catch (JOSEException e) {
            throw new IllegalStateException("the service account's key can't sign", e);
        }
        var response = send(HttpRequest.newBuilder(URI.create(key.tokenUri()))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type="
                        + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", StandardCharsets.UTF_8)
                        + "&assertion=" + assertion.serialize()))
                .build());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("the provider gave no access token: " + response.statusCode());
        }
        return json.readTree(response.body()).get("access_token").asString();
    }

    private record ServiceAccount(
            String clientEmail, @Nullable String keyId, String tokenUri, RSAPrivateKey privateKey) {}

    private ServiceAccount serviceAccount() throws IOException {
        var text = settings.credentials().strip();
        if (text.isEmpty()) {
            throw new IllegalStateException("identity.provider-admin.credentials isn't set");
        }
        if (text.startsWith("file:")) {
            text = Files.readString(Path.of(text.substring("file:".length())));
        }
        var node = json.readTree(text);
        var pem = node.get("private_key")
                .asString()
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        try {
            var key = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
            var keyId = node.has("private_key_id") ? node.get("private_key_id").asString() : null;
            var tokenUri =
                    node.has("token_uri") ? node.get("token_uri").asString() : "https://oauth2.googleapis.com/token";
            return new ServiceAccount(node.get("client_email").asString(), keyId, tokenUri, key);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("the service account's private key can't be read", e);
        }
    }
}
