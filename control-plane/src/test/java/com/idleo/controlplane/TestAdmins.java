package com.idleo.controlplane;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.identity.AdminRecords;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.support.WebApplicationContextUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

/**
 * Admins for tests in any package (ADR 0027): a user made an admin as {@code grant-admin} would, with their
 * authenticator set up and an admin session started through the real endpoints. The codes are worked out here,
 * independently of the application's own TOTP code, from RFC 6238.
 */
public final class TestAdmins {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private TestAdmins() {}

    private static MockHttpServletRequest asTheConsoleWrites(MockHttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            return request;
        }
        if (request.getHeader("Idempotency-Key") == null) {
            request.addHeader("Idempotency-Key", UUID.randomUUID().toString());
        }
        if (request.getHeader("If-Match") != null) {
            return request;
        }
        var context = WebApplicationContextUtils.getRequiredWebApplicationContext(request.getServletContext());
        try {
            var chain = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class)
                    .getHandler(request);
            if (chain != null && chain.getHandler() instanceof HandlerMethod handler) {
                var declared = handler.getMethodAnnotation(RequiresPermission.class);
                if (declared != null && !declared.record().isBlank()) {
                    @SuppressWarnings("unchecked")
                    var variables =
                            (Map<String, String>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
                    var version = context.getBeansOfType(AdminRecords.class).values().stream()
                            .map(records -> records.versions().get(declared.record()))
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElseThrow()
                            .apply(variables == null ? Map.of() : variables);
                    // No such record: anything will do, and the handler says it isn't there.
                    request.addHeader("If-Match", String.valueOf(version.orElse(1)));
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return request;
    }

    /** A signed-in admin: their ID token's header, user id, authenticator secret and admin session. */
    public record TestAdmin(String bearer, UUID id, byte[] secret, String session) {

        /**
         * The request, as the console sends it: the ID token and the admin session, and for a write a new Idempotency-Key
         * and the If-Match of the record as it is now, unless the test sets its own.
         */
        public MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request) {
            return request.header("Authorization", bearer)
                    .header("Admin-Session", session)
                    .with(TestAdmins::asTheConsoleWrites);
        }

        /** The request with only the ID token and the admin session: for a test of what the rest is for. */
        public MockHttpServletRequestBuilder bare(MockHttpServletRequestBuilder request) {
            return request.header("Authorization", bearer).header("Admin-Session", session);
        }
    }

    /** A new user, made an admin, enrolled, with an admin session; their token outlives the tests' clock moves. */
    public static TestAdmin signIn(MockMvc mvc, JdbcTemplate jdbc, Clock clock) throws Exception {
        return signIn(mvc, jdbc, clock, Duration.ofHours(12));
    }

    /** The same, with a token that outlives {@code lifetime}, for tests that move the clock by days. */
    public static TestAdmin signIn(MockMvc mvc, JdbcTemplate jdbc, Clock clock, Duration lifetime) throws Exception {
        var user = TestUsers.signUpLasting(mvc, lifetime);
        grant(jdbc, user.id());
        return enrol(mvc, user, clock);
    }

    private static TestAdmin enrol(MockMvc mvc, TestUsers.TestUser user, Clock clock) throws Exception {
        var enrolment =
                JSON.readTree(mvc.perform(post("/admin/v1/second-factor").header("Authorization", user.bearer()))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
        var secret = base32(enrolment.get("secret").asString());
        var confirmed = JSON.readTree(mvc.perform(post("/admin/v1/second-factor/confirm")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"totp\":\"" + code(secret, clock) + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
        return new TestAdmin(
                user.bearer(), user.id(), secret, confirmed.get("token").asString());
    }

    /**
     * A new admin session for an enrolled admin, from a code half a minute on (a code is accepted once), as the
     * console's code check does. Returns its token.
     */
    public static String signInAgain(MockMvc mvc, TestAdmin admin, MutableClock clock) throws Exception {
        clock.advance(Duration.ofSeconds(30));
        return JSON.readTree(mvc.perform(post("/admin/v1/session")
                                .header("Authorization", admin.bearer())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"totp\":\"" + code(admin.secret(), clock) + "\"}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("token")
                .asString();
    }

    /**
     * Gives the admin's session a recent factor, as the console's step-up does: a code half a minute on, since a code is
     * accepted once. For a test that moved the clock past the five minutes a sensitive action allows.
     */
    public static void stepUp(MockMvc mvc, TestAdmin admin, MutableClock clock) throws Exception {
        clock.advance(Duration.ofSeconds(30));
        mvc.perform(admin.as(post("/admin/v1/session/step-up"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"totp\":\"" + code(admin.secret(), clock) + "\"}"))
                .andExpect(status().isOk());
    }

    /**
     * A second Owner approves what {@code asked} was answered with, as the console's Approvals screen does: for a test of
     * what a gated action does once it runs. Returns the approval's answer.
     */
    public static void approve(MockMvc mvc, JdbcTemplate jdbc, Clock clock, String asked) throws Exception {
        var answer = approval(mvc, jdbc, clock, asked);
        if (answer.getStatus() != 200) {
            throw new AssertionError("the approval was refused: " + answer.getContentAsString());
        }
    }

    /** The same, for a test that expects it may be refused: the answer, as it is. */
    public static MockHttpServletResponse approval(MockMvc mvc, JdbcTemplate jdbc, Clock clock, String asked)
            throws Exception {
        var id = JSON.readTree(asked).get("id").asString();
        // Its token outlasts whatever a test has done to the clock.
        var second = signIn(mvc, jdbc, clock, Duration.ofDays(3_000));
        return mvc.perform(second.as(post("/admin/v1/approvals/" + id + "/approve"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"checked by a second admin\"}"))
                .andReturn()
                .getResponse();
    }

    /** Makes the user an admin and an Owner, as {@code grant-admin --role owner} does. */
    public static void grant(JdbcTemplate jdbc, UUID userId) {
        grant(jdbc, userId, "owner");
    }

    /** Makes the user an admin holding these roles, none for an admin who may only sign in. */
    public static void grant(JdbcTemplate jdbc, UUID userId, String... roles) {
        jdbc.update(
                "insert into identity.admins (user_id, granted_by, granted_at) values (?, 'tests', ?)",
                userId,
                TestTime.sqlNow());
        for (var role : roles) {
            jdbc.update(
                    "insert into identity.admin_role_grants (user_id, role_id, granted_by, granted_at)"
                            + " values (?, ?, 'tests', ?)",
                    userId,
                    role,
                    TestTime.sqlNow());
        }
    }

    /** A new admin holding exactly these roles, enrolled, with an admin session. */
    public static TestAdmin signInAs(MockMvc mvc, JdbcTemplate jdbc, Clock clock, String... roles) throws Exception {
        var user = TestUsers.signUpLasting(mvc, Duration.ofDays(30));
        grant(jdbc, user.id(), roles);
        return enrol(mvc, user, clock);
    }

    /** The code an authenticator shows now. */
    public static String code(byte[] secret, Clock clock) {
        return code(secret, Math.floorDiv(clock.instant().getEpochSecond(), 30));
    }

    /** The code for one 30-second time step (RFC 6238, HMAC-SHA1, 6 digits). */
    public static String code(byte[] secret, long step) {
        try {
            var mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            var hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = hash[19] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24)
                    | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8)
                    | (hash[offset + 3] & 0xff);
            return String.format(Locale.ROOT, "%06d", binary % 1_000_000);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** RFC 4648 base32, without padding, as the enrolment shows the secret. */
    public static byte[] base32(String text) {
        var alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        var out = new java.io.ByteArrayOutputStream();
        int buffer = 0;
        int bits = 0;
        for (char c : text.toCharArray()) {
            buffer = (buffer << 5) | alphabet.indexOf(c);
            bits += 5;
            if (bits >= 8) {
                out.write((buffer >> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }
}
