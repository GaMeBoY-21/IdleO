package com.idleo.controlplane;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jwt.SignedJWT;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/** Fake users for tests in any package: each signs in once, which creates them. */
public final class TestUsers {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TestUsers() {}

    /** A signed-in fake user: their bearer header and our user id. */
    public record TestUser(String bearer, UUID id) {}

    public static TestUser signUp(MockMvc mvc) throws Exception {
        return signUp(mvc, TestIssuers.get().validToken());
    }

    /** A user whose verified address is {@code email}, for tests about mail to a particular address. */
    public static TestUser signUpWithEmail(MockMvc mvc, String email) throws Exception {
        return signUp(mvc, TestIssuers.get().token(claims -> claims.claim("email", email)));
    }

    /** A user whose token outlives {@code lifetime}, for tests that move the clock forward. */
    public static TestUser signUpLasting(MockMvc mvc, Duration lifetime) throws Exception {
        var expires = Date.from(TestTime.now().plus(lifetime));
        return signUp(mvc, TestIssuers.get().token(claims -> claims.expirationTime(expires)));
    }

    /** A user with this address whose token outlives {@code lifetime}. */
    public static TestUser signUpWithEmailLasting(MockMvc mvc, String email, Duration lifetime) throws Exception {
        var expires = Date.from(TestTime.now().plus(lifetime));
        return signUp(
                mvc,
                TestIssuers.get().token(claims -> claims.claim("email", email).expirationTime(expires)));
    }

    /** A user signed in as {@code subject} at the provider, whose token outlives {@code lifetime}. */
    public static TestUser signUpAs(MockMvc mvc, String subject, String email, Duration lifetime) throws Exception {
        return signUp(mvc, bearer(subject, email, TestTime.now(), lifetime).substring("Bearer ".length()));
    }

    /**
     * A bearer header for the person signed in as {@code subject}, as if they signed in at the provider at {@code
     * signedIn} (the token's {@code auth_time}), for tests of what needs a recent sign-in.
     */
    public static String bearer(String subject, String email, Instant signedIn, Duration lifetime) {
        var expires = Date.from(TestTime.now().plus(lifetime));
        return "Bearer "
                + TestIssuers.get()
                        .token(claims -> claims.subject(subject)
                                .claim("email", email)
                                .claim("auth_time", signedIn.getEpochSecond())
                                .expirationTime(expires));
    }

    /**
     * The same person signing in again at the provider a moment from now, as they must after their sign-ins were ended (a
     * suspension, a sign-out everywhere: ADR 0068).
     */
    public static TestUser signInAgain(TestUser user) throws Exception {
        var claims =
                SignedJWT.parse(user.bearer().substring("Bearer ".length())).getJWTClaimsSet();
        return new TestUser(
                bearer(
                        claims.getSubject(),
                        claims.getStringClaim("email"),
                        TestTime.now().plusSeconds(2),
                        Duration.ofDays(1)),
                user.id());
    }

    /**
     * A user who hasn't accepted the Terms and the privacy notice, for tests of what that means (ADR 0038). Every other user
     * here has, as a person does at their first sign-in: the API refuses to create anything for one who hasn't.
     */
    public static TestUser signUpWithoutTerms(MockMvc mvc) throws Exception {
        return signUp(mvc, TestIssuers.get().validToken(), false);
    }

    /**
     * A user who hasn't chosen a username yet, as an account from before usernames is (ADR 0077). Every other user here
     * has one, as a person does at their first sign-in: the API refuses all but setting an account up until then.
     */
    public static TestUser signUpWithoutUsername(MockMvc mvc) throws Exception {
        return signUp(mvc, TestIssuers.get().validToken(), true, false);
    }

    /** Gives {@code user} the username {@code name}, as the "Choose a username" step does. */
    public static void chooseUsername(MockMvc mvc, TestUser user, String name) throws Exception {
        mvc.perform(put("/v1/me/username")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", "\"" + UUID.randomUUID() + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\"}".formatted(name)))
                .andExpect(status().isOk());
    }

    /**
     * A username nobody has: twelve random letters after a t. None is a vowel or an f, so chance never spells one of the
     * refused names (reserved-usernames.txt).
     */
    public static String freshUsername() {
        var letters = "bcdghjklmnpqrstvwxyz";
        var random = ThreadLocalRandom.current();
        var name = new StringBuilder("t");
        for (int i = 0; i < 12; i++) {
            name.append(letters.charAt(random.nextInt(letters.length())));
        }
        return name.toString();
    }

    private static TestUser signUp(MockMvc mvc, String token) throws Exception {
        return signUp(mvc, token, true);
    }

    private static TestUser signUp(MockMvc mvc, String token, boolean acceptTerms) throws Exception {
        return signUp(mvc, token, acceptTerms, true);
    }

    private static TestUser signUp(MockMvc mvc, String token, boolean acceptTerms, boolean username) throws Exception {
        var bearer = "Bearer " + token;
        var body = mvc.perform(get("/v1/me").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        var me = JSON.readTree(body);
        if (acceptTerms && !me.get("notices").get("accepted").asBoolean()) {
            mvc.perform(post("/v1/me/notices")
                            .header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"termsVersion\":\"%s\",\"privacyVersion\":\"%s\",\"ageConfirmed\":true}"
                                    .formatted(
                                            me.get("notices")
                                                    .get("termsVersion")
                                                    .asString(),
                                            me.get("notices")
                                                    .get("privacyVersion")
                                                    .asString())))
                    .andExpect(status().isOk());
        }
        var user = new TestUser(bearer, UUID.fromString(me.get("id").asString()));
        if (username && me.get("username").isNull()) {
            chooseUsername(mvc, user, freshUsername());
        }
        return user;
    }
}
