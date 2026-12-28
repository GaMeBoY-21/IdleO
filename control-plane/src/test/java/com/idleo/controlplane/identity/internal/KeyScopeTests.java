package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.Notices;
import com.idleo.controlplane.SignedOutCalls;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What each API key may do, for every operation of the contract, and what bounds a key (ADR 0088). */
@ControlPlaneTest
class KeyScopeTests {

    private static final Path CONTRACT = Path.of("..", "api", "openapi.yaml");

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    ApiKeyStore store;

    @Autowired
    SignedOutCalls signedOut;

    private final JsonMapper json = JsonMapper.builder().build();
    private TestUsers.TestUser user;

    @BeforeEach
    void signIn() throws Exception {
        user = TestUsers.signUpLasting(mvc, Duration.ofHours(2));
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    private record Operation(String method, String path, String scope) {}

    /** Every operation of the renter and host API, with what the contract says a key needs for it. */
    @SuppressWarnings("unchecked")
    private static List<Operation> operations() throws Exception {
        Map<String, Object> contract = new Yaml().load(Files.readString(CONTRACT));
        var found = new ArrayList<Operation>();
        ((Map<String, Map<String, Map<String, Object>>>) contract.get("paths")).forEach((path, item) -> {
            if (path.startsWith("/v1/")) {
                item.forEach((method, operation) -> found.add(new Operation(
                        method.toUpperCase(Locale.ROOT),
                        path,
                        String.valueOf(operation.get(KeyScopeContract.EXTENSION)))));
            }
        });
        return found;
    }

    private String key(String fields) throws Exception {
        return make(fields).get("key").asString();
    }

    private JsonNode make(String fields) throws Exception {
        return json.readTree(mvc.perform(post("/v1/api-keys")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"a key\"," + fields + "}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private static String scopes(Set<KeyScope> scopes) {
        return "\"scopes\":"
                + scopes.stream().map(scope -> '"' + scope.code() + '"').collect(Collectors.joining(",", "[", "]"));
    }

    /** The problem a call with this key meets, or "" when the key's rules let it past. */
    private String refused(Operation operation, String key) throws Exception {
        var body = mvc.perform(request(
                                HttpMethod.valueOf(operation.method()),
                                URI.create(operation
                                        .path()
                                        .replaceAll(
                                                "\\{[^}]+}", UUID.randomUUID().toString())))
                        .header("Authorization", "Bearer " + key)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        for (var problem : new String[] {"api-key-scope", "browser-sign-in-required", "api-key-read-only"}) {
            if (body.contains("/problems/" + problem)) {
                return problem;
            }
        }
        return "";
    }

    @Test
    void everyOperationOpensOnlyToAKeyWithTheScopeTheContractNames() throws Exception {
        var with = new HashMap<String, String>();
        var without = new HashMap<String, String>();
        for (var scope : KeyScope.values()) {
            // An account of its own for each, since one holds only so many keys.
            signIn();
            with.put(scope.code(), key(scopes(EnumSet.of(scope))));
            without.put(scope.code(), key(scopes(EnumSet.complementOf(EnumSet.of(scope)))));
        }
        signIn();
        var everyKey = new ArrayList<String>(with.values());
        everyKey.add(key("\"scope\":\"read\""));
        everyKey.add(key("\"scope\":\"full\""));
        var wrong = new ArrayList<String>();
        var used = EnumSet.noneOf(KeyScope.class);
        for (var operation : operations()) {
            switch (operation.scope()) {
                case "never" -> {
                    for (var key : everyKey) {
                        if (!refused(operation, key).equals("browser-sign-in-required")) {
                            wrong.add(operation + " is open to a key");
                        }
                    }
                }
                case "any" -> {
                    if (refused(operation, with.get("gpu:read")).equals("api-key-scope")) {
                        wrong.add(operation + " asks for a scope");
                    }
                }
                case "null" -> {
                    if (!signedOut.needsNoOne(HttpMethod.valueOf(operation.method()), operation.path())) {
                        wrong.add(operation + " names no scope in the contract");
                    }
                }
                default -> {
                    used.add(KeyScope.of(operation.scope()).orElseThrow());
                    if (!refused(operation, with.get(operation.scope())).isEmpty()) {
                        wrong.add(operation + " refuses a key with its scope");
                    }
                    if (!refused(operation, without.get(operation.scope())).equals("api-key-scope")) {
                        wrong.add(operation + " is open to a key without its scope");
                    }
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(used).as("scopes that open something").containsExactlyInAnyOrder(KeyScope.values());
    }

    @Test
    void readAndFullKeysReachWhatTheyDidAndNoMore() throws Exception {
        var read = key("\"scope\":\"read\"");
        var full = key("\"scope\":\"full\"");
        var wrong = new ArrayList<String>();
        for (var operation : operations()) {
            if (operation.scope().equals("null") || operation.scope().equals("never")) {
                continue;
            }
            var reads = operation.method().equals("GET");
            if (!refused(operation, read).equals(reads ? "" : "api-key-read-only")) {
                wrong.add(operation + " with a read key");
            }
            if (!refused(operation, full).isEmpty()) {
                wrong.add(operation + " with a full key");
            }
        }
        assertThat(wrong).isEmpty();
    }

    /** Endpoints as Spring would hand them to the check at start. */
    static class Endpoints {
        public void unmarked() {}

        @NeedsKeyScope(KeyScope.GPU_READ)
        @com.idleo.controlplane.identity.BrowserSignInOnly
        public void twice() {}

        @NeedsKeyScope(KeyScope.GPU_READ)
        public void marked(CurrentUser user) {}
    }

    @Test
    void anEndpointThatNamesNoScopeStopsTheStart() throws Exception {
        var handlers = new HashMap<RequestMappingInfo, HandlerMethod>();
        for (var method : Arrays.stream(Endpoints.class.getDeclaredMethods())
                .filter(one -> !one.isSynthetic())
                .toList()) {
            handlers.put(
                    RequestMappingInfo.paths("/v1/" + method.getName())
                            .methods(RequestMethod.GET)
                            .build(),
                    new HandlerMethod(new Endpoints(), method));
        }
        assertThat(KeyScopeCheck.undeclared(handlers, signedOut)).containsExactly("GET /v1/twice", "GET /v1/unmarked");
    }

    @Test
    void aKeyWithScopesOfItsOwnRevokesOnlyItself() throws Exception {
        var other = make("\"scope\":\"read\"").get("id").asString();
        var mine = make(scopes(EnumSet.allOf(KeyScope.class)));
        var key = "Bearer " + mine.get("key").asString();

        mvc.perform(delete("/v1/api-keys/" + other).header("Authorization", key))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("/problems/browser-sign-in-required"));
        mvc.perform(delete("/v1/api-keys/" + mine.get("id").asString()).header("Authorization", key))
                .andExpect(status().isNoContent());
        mvc.perform(get("/v1/me").header("Authorization", key)).andExpect(status().isUnauthorized());
    }

    @Test
    void aKeyStopsWorkingAtItsEndDate() throws Exception {
        var ends = clock.instant().plus(Duration.ofMinutes(30));
        var key = "Bearer " + key("\"scope\":\"read\",\"expiresAt\":\"" + ends + "\"");

        mvc.perform(get("/v1/me").header("Authorization", key)).andExpect(status().isOk());
        clock.advance(Duration.ofMinutes(30));
        mvc.perform(get("/v1/me").header("Authorization", key))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.type").value("/problems/unauthenticated"));
    }

    @Test
    void anOwnerIsToldOfANewKeyAndOnceOfOneNobodyUses() throws Exception {
        var made = make("\"scope\":\"read\"");
        var id = UUID.fromString(made.get("id").asString());
        var told = Notices.await(jdbc, user.id(), "api-keys", 1);
        assertThat(told.getFirst()).containsEntry("title", "New API key made");

        // Last used 91 days ago, as if time had passed: the clock is shared with other tests.
        jdbc.update("update identity.api_keys set created_at = created_at - interval '91 days' where id = ?", id);
        store.tellUnused(Duration.ofDays(90));
        assertThat(Notices.await(jdbc, user.id(), "api-keys", 2))
                .anySatisfy(notice -> assertThat(notice).containsEntry("title", "An API key you no longer use"));
        store.tellUnused(Duration.ofDays(90));
        assertThat(jdbc.queryForObject(
                        "select unused_told_at is not null from identity.api_keys where id = ?", Boolean.class, id))
                .isTrue();
        // Using it again forgets that it was told.
        mvc.perform(get("/v1/me")
                        .header("Authorization", "Bearer " + made.get("key").asString()))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject(
                        "select unused_told_at is null from identity.api_keys where id = ?", Boolean.class, id))
                .isTrue();
    }

    @Test
    void whereAKeyWasUsedIsACountryAndOnlyOneTheEdgeNamed() {
        var call = new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(call));
        try {
            var country = new RequestCountry("CF-IPCountry");
            assertThat(country.current()).isNull();
            call.addHeader("CF-IPCountry", "IN");
            assertThat(country.current()).isEqualTo("IN");
            assertThat(new RequestCountry("").current()).isNull();
            // What the edge says of an address it can't place, and anything that isn't a country's code.
            for (var odd : List.of("XX", "T1", "in", "<script>")) {
                call.removeHeader("CF-IPCountry");
                call.addHeader("CF-IPCountry", odd);
                assertThat(country.current()).as(odd).isNull();
            }
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }
}
