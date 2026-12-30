package com.idleo.controlplane;

import static com.idleo.controlplane.AccessMatrixTests.key;
import static com.idleo.controlplane.AccessMatrixTests.operations;
import static com.idleo.controlplane.AccessMatrixTests.owner;
import static com.idleo.controlplane.AccessMatrixTests.things;
import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.AccessMatrixTests.Operation;
import com.idleo.controlplane.billing.internal.TestCredit;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Nobody reaches another person's things by any way but a path (ADR 0088), for every operation of {@code api/openapi.yaml}, so
 * a new one fails here until it's covered. Paths with an id are AccessMatrixTests'. Here, by sign-in and by key:
 *
 * <ul>
 *   <li>every list and read without an id, with each of its filters and cursors given the owner's own values;
 *   <li>every body that takes an id, given the owner's: the answer is the one for an id nobody has;
 *   <li>every Idempotency-Key, sent again by someone else: never the first person's answer;
 *   <li>every write, with fields added that aren't the caller's to set: none of them is taken.
 * </ul>
 */
@ControlPlaneTest
class AnotherPersonsThingsTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern UUIDS =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    Environment environment;

    @Autowired
    MutableClock clock;

    @Autowired
    ApplicationContext context;

    private Map<String, Object> contract;
    private People.Made owner;
    private TestUsers.TestUser other;
    private Map<String, String> callers;
    /** Whatever would show the owner's things: their marker and address, and the id of each thing they have. */
    private Set<String> theirs;

    @BeforeEach
    void people() throws Exception {
        contract = new Yaml().load(Files.readString(java.nio.file.Path.of("..", "api", "openapi.yaml")));
        owner = owner(mvc, jdbc, environment, clock);
        other = TestUsers.signUp(mvc);
        callers = new TreeMap<>(Map.of("signed in", other.bearer(), "with a key", "Bearer " + key(mvc, other)));
        theirs = new LinkedHashSet<>(
                List.of(owner.marker(), owner.email(), owner.user().id().toString()));
        things(jdbc, owner.user().id()).values().forEach(theirs::addAll);
        for (var table : List.of("payouts.payouts", "notifications.notifications", "trust.enforcements")) {
            theirs.addAll(jdbc.queryForList(
                    "select id from " + table + " where user_id = ?",
                    String.class,
                    owner.user().id()));
        }
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    /** Hosting opened for this person, as an invite code would (ADR 0058). */
    private void mayHost(UUID person) {
        jdbc.update(
                "insert into identity.user_sides (user_id, side, unlocked_at) values (?, 'hosting', ?)"
                        + " on conflict do nothing",
                person,
                TestTime.sqlNow());
    }

    /** The owner's own thing of this kind. */
    private String one(String sql) {
        return jdbc.queryForList(sql, String.class, owner.user().id()).getFirst();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> spec(Operation operation) {
        var paths = (Map<String, Map<String, Object>>) contract.get("paths");
        return (Map<String, Object>)
                paths.get(operation.path()).get(operation.method().toLowerCase(java.util.Locale.ROOT));
    }

    @SuppressWarnings("unchecked")
    private List<String> parameters(Operation operation, String in) {
        return ((List<Map<String, Object>>) spec(operation).getOrDefault("parameters", List.of()))
                .stream()
                        .filter(parameter -> in.equals(parameter.get("in")))
                        .map(parameter -> (String) parameter.get("name"))
                        .toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> resolved(Map<String, Object> schema) {
        if (!(schema.get("$ref") instanceof String ref)) {
            return schema;
        }
        var schemas =
                (Map<String, Map<String, Object>>) ((Map<String, Object>) contract.get("components")).get("schemas");
        return java.util.Objects.requireNonNull(schemas.get(ref.substring(ref.lastIndexOf('/') + 1)));
    }

    @SuppressWarnings("unchecked")
    private @Nullable Map<String, Object> body(Operation operation) {
        var request = (Map<String, Object>) spec(operation).get("requestBody");
        if (request == null) {
            return null;
        }
        var json = ((Map<String, Map<String, Object>>) request.get("content")).get("application/json");
        return json == null ? null : resolved((Map<String, Object>) json.get("schema"));
    }

    /** Every field of a body, at any depth, as {@code name}, {@code name[]} or {@code name.*}, with its schema. */
    @SuppressWarnings("unchecked")
    private void fields(Map<String, Object> schema, String at, Map<String, Map<String, Object>> found, int depth) {
        var here = resolved(schema);
        if (depth > 6) {
            return;
        }
        ((Map<String, Map<String, Object>>) here.getOrDefault("properties", Map.of())).forEach((name, field) -> {
            var path = at.isEmpty() ? name : at + "." + name;
            found.put(path, resolved(field));
            fields(field, path, found, depth + 1);
        });
        if (here.get("items") instanceof Map<?, ?> items) {
            found.put(at + "[]", resolved((Map<String, Object>) items));
            fields((Map<String, Object>) items, at + "[]", found, depth + 1);
        }
        if (here.get("additionalProperties") instanceof Map<?, ?> values) {
            fields((Map<String, Object>) values, at + ".*", found, depth + 1);
        }
    }

    private Map<String, Map<String, Object>> fields(Operation operation) {
        var found = new TreeMap<String, Map<String, Object>>();
        var body = body(operation);
        if (body != null) {
            fields(body, "", found, 0);
        }
        return found;
    }

    private MockHttpServletResponse send(
            Operation operation, String path, String who, @Nullable String body, @Nullable String idempotencyKey)
            throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
                        org.springframework.http.HttpMethod.valueOf(operation.method()), java.net.URI.create(path))
                .header("Authorization", who)
                .header(
                        "Idempotency-Key",
                        idempotencyKey == null ? UUID.randomUUID().toString() : idempotencyKey);
        if (parameters(operation, "header").contains("If-Match")) {
            var now = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                    java.net.URI.create(path))
                            .header("Authorization", who))
                    .andReturn()
                    .getResponse();
            request.header("If-Match", String.valueOf(now.getHeader("ETag")));
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    private List<String> shown(MockHttpServletResponse response) throws Exception {
        var said = response.getContentAsString()
                + response.getHeaderNames().stream().map(response::getHeaders).toList();
        return theirs.stream().filter(said::contains).toList();
    }

    /** A value for each query field that could reach another person's things; none for one that can't name any. */
    private List<String> asked(String parameter) {
        return switch (parameter) {
            case "session" -> List.of(one("select id from sessions.sessions where renter_id = ?"));
            // The owner's own ids and cursors, in each form a list gives them.
            case "cursor", "before" -> {
                var values = new ArrayList<String>();
                for (var sql : List.of(
                        "select id from sessions.sessions where renter_id = ?",
                        "select id from sessions.uploads where user_id = ?",
                        "select id from notifications.notifications where user_id = ?",
                        "select id from trust.disputes where renter_id = ?",
                        "select id from payouts.payouts where user_id = ?")) {
                    values.add(one(sql));
                    values.add(java.util.Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(values.getLast().getBytes(StandardCharsets.UTF_8)));
                }
                yield values;
            }
            case "limit" -> List.of("100");
            case "active", "archived", "free", "everyone" -> List.of("true", "false");
            case "offset" -> List.of("0", "1");
            case "year" -> List.of("2026");
            // A statement's month: only ever of the asker's own payouts.
            case "month" -> List.of("2026-12");
            case "format" -> List.of("json", "csv");
            case "code" -> List.of("AAAA-AAAA");
            // What a GPU is, and what a price is in: about laptops and the market, naming no person's thing.
            case "vramMb",
                    "model",
                    "gpuModel",
                    "minGpuMemoryMb",
                    "maxPricePerHour",
                    "reliability",
                    "minDownloadKbps",
                    "minCpuCores",
                    "minMemoryMb",
                    "minFreeDiskMb",
                    "country",
                    "currency",
                    "minCuda",
                    "templateId",
                    "sort" -> List.of();
            default ->
                throw new AssertionError(
                        "the query field " + parameter + " is new: say here what of another person's it could name");
        };
    }

    @Test
    void noListFilterOrCursorShowsAnotherPersonsThings() throws Exception {
        var wrong = new ArrayList<String>();
        var cursors = 0;
        for (var operation : operations()) {
            if (operation.admin()
                    || !operation.method().equals("GET")
                    || operation.path().contains("{")) {
                continue;
            }
            var questions = new ArrayList<>(List.of(""));
            for (var parameter : parameters(operation, "query")) {
                for (var value : asked(parameter)) {
                    questions.add("?" + parameter + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8));
                }
                if (parameter.equals("cursor")) {
                    // The cursor the owner's own list gives them, when they have more than one thing in it.
                    var first = send(
                                    operation,
                                    operation.path() + "?limit=1",
                                    owner.user().bearer(),
                                    null,
                                    null)
                            .getContentAsString();
                    if (first.startsWith("{")
                            && JSON.readTree(first).path("nextCursor").isString()) {
                        cursors++;
                        questions.add("?cursor="
                                + URLEncoder.encode(
                                        JSON.readTree(first).get("nextCursor").asString(), StandardCharsets.UTF_8));
                    }
                }
            }
            for (var question : questions) {
                for (var caller : callers.entrySet()) {
                    var response = send(operation, operation.path() + question, caller.getValue(), null, null);
                    // What the caller asked about is theirs to see again, in a problem's `instance`.
                    var seen = shown(response).stream()
                            .filter(thing -> !question.contains(thing))
                            .toList();
                    if (!seen.isEmpty() || response.getStatus() >= 500) {
                        wrong.add(operation + question + " " + caller.getKey() + " answered " + response.getStatus()
                                + " and showed " + seen);
                    }
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(cursors)
                .as("lists whose own cursor was tried by another person")
                .isPositive();
    }

    /** Each body that takes an id, with the owner's in its place ({@code %s}), otherwise right. */
    private Map<String, List<Reference>> references() {
        var session = "select id from sessions.sessions where renter_id = ?";
        var booking = "{\"templateId\":\"%s\",\"maxPricePaisePerMin\":20,\"maxSpendPaise\":1000,%s}";
        var upload = new Reference(
                "inputs.*.uploadId",
                booking.formatted("echo-input", "\"inputs\":{\"data\":{\"uploadId\":\"%s\"}}"),
                "select id from sessions.uploads where user_id = ?");
        var image = new Reference(
                "imageId",
                booking.formatted("custom-image", "\"imageId\":\"%s\""),
                "select id from images.images where user_id = ?");
        var messages = "select id from messaging.threads where ? in (renter_id, host_id)";
        var references = new TreeMap<String, List<Reference>>();
        references.put("POST /v1/sessions", List.of(upload, image));
        references.put("POST /v1/session-quotes", List.of(upload, image));
        references.put(
                "POST /v1/disputes",
                List.of(new Reference("sessionId", "{\"sessionId\":\"%s\",\"reason\":\"slow\"}", session)));
        references.put(
                "POST /v1/support/tickets",
                List.of(
                        new Reference(
                                "sessionId",
                                "{\"topic\":\"session\",\"message\":\"it was slow\",\"replyTo\":\"a@example.com\",\"elapsedMs\":5000,\"sessionId\":\"%s\"}",
                                session),
                        new Reference(
                                "hostId",
                                "{\"topic\":\"hosting\",\"message\":\"it was slow\",\"replyTo\":\"a@example.com\",\"elapsedMs\":5000,\"hostId\":\"%s\"}",
                                "select id from hosts.hosts where owner_user_id = ? and removed_at is null")));
        references.put(
                "POST /v1/notifications/read",
                List.of(new Reference(
                        "id",
                        "{\"id\":\"%s\"}",
                        "select id from notifications.notifications where user_id = ? and read_at is null")));
        references.put(
                "POST /v1/messages/delivered",
                List.of(new Reference(
                        "positions[].threadId",
                        "{\"positions\":[{\"threadId\":\"%s\",\"upTo\":\"" + UUID.randomUUID() + "\"}]}",
                        messages)));
        return references;
    }

    /** One field of a body that takes an id, and the query for the owner's. */
    record Reference(String field, String body, String owners) {}

    /** Ids in bodies that name nobody's thing, or one the path already made the caller's; each with why. */
    private static final Map<String, String> NOT_ANYONES = Map.of(
            "fxQuoteId", "the exchange rates everyone is quoted",
            "gpu", "a listing, which any renter sees and only its laptop's owner can't rent (PickedGpuTests)",
            "challengeId", "a passkey's challenge, looked up with the caller's own id (PasskeyTests)",
            "requestId", "a deletion request, which needs the token from its owner's email (DeletionTests)",
            "installId", "one device's setup, before anyone has signed in on it",
            "upTo",
                    "a place in the caller's own messages, or in a thread checked first: compared by order, never looked up",
            "replyTo", "a message in the thread the path names, looked up within it",
            "messageId", "a message in the thread the path names, looked up within it",
            "before", "a place in the thread the path names",
            "attachments[]", "uploads for an appeal on the caller's own enforcement, checked as theirs (AppealTests)");

    @Test
    void anotherPersonsIdInABodyIsAnIdNobodyHas() throws Exception {
        var references = references();
        var uncovered = new ArrayList<String>();
        var wrong = new ArrayList<String>();
        for (var operation : operations()) {
            if (operation.admin()) {
                continue;
            }
            var tried = references.getOrDefault(operation.toString(), List.of());
            fields(operation).forEach((field, schema) -> {
                if ("uuid".equals(schema.get("format"))
                        && tried.stream()
                                .noneMatch(reference -> reference.field().equals(field))
                        && !NOT_ANYONES.containsKey(field.substring(field.lastIndexOf('.') + 1))
                        // On a path with an id, whose it is was checked before its body: a session in a thread's.
                        && !(operation.path().contains("{") && field.equals("sessionId"))) {
                    uncovered.add(operation + " " + field);
                }
            });
            for (var reference : tried) {
                var id = one(reference.owners());
                for (var caller : callers.entrySet()) {
                    var real = send(
                            operation,
                            operation.path(),
                            caller.getValue(),
                            reference.body().formatted(id),
                            null);
                    var nobody = UUID.randomUUID().toString();
                    var none = send(
                            operation,
                            operation.path(),
                            caller.getValue(),
                            reference.body().formatted(nobody),
                            null);
                    var said = real.getContentAsString().replace(id, "{id}");
                    if (real.getStatus() != none.getStatus()
                            || !UUIDS.matcher(said)
                                    .replaceAll("{id}")
                                    .equals(UUIDS.matcher(none.getContentAsString())
                                            .replaceAll("{id}"))
                            || theirs.stream().anyMatch(said::contains)
                            || real.getStatus() == 201) {
                        wrong.add(operation + " " + reference.field() + " " + caller.getKey() + " answered "
                                + real.getStatus() + " " + said + " where an id nobody has answers " + none.getStatus()
                                + " " + none.getContentAsString());
                    }
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(uncovered).as("bodies that take an id nothing here tries").isEmpty();
        // Marking the owner's notification read answers as for one nobody has, and left it unread.
        assertThat(jdbc.queryForObject(
                        "select count(*) from notifications.notifications where user_id = ? and read_at is not null",
                        Integer.class,
                        owner.user().id()))
                .isZero();
    }

    /** A body that makes a thing for each call that takes an Idempotency-Key without an id in its path. */
    private static final Map<String, String> MAKES = Map.of(
            "POST /v1/api-keys", "{\"name\":\"a key\",\"scope\":\"read\"}",
            "POST /v1/hosts", "{\"name\":\"a laptop\"}",
            "POST /v1/images", "{\"reference\":\"docker.io/library/python:3.13\"}",
            "POST /v1/payout-details/upi-checks", "{\"vpa\":\"someone@okicici\"}",
            "POST /v1/sessions",
                    "{\"templateId\":\"cuda-smoke-test\",\"maxPricePaisePerMin\":20,\"maxSpendPaise\":1000}",
            "POST /v1/support/tickets",
                    "{\"topic\":\"money\",\"message\":\"Hello.\",\"replyTo\":\"replay@example.com\",\"elapsedMs\":9000}",
            "POST /v1/uploads", "{\"name\":\"a.txt\",\"files\":[{\"path\":\"a.txt\",\"sizeBytes\":5}]}",
            "POST /v1/wallet/topups", "{\"amountPaise\":10000}");

    /** The calls with an Idempotency-Key that make nothing a second person could be shown, and why. */
    private static final Map<String, String> MAKES_NOTHING = Map.of(
            "PUT /v1/me/username", "a name can be one person's only, and its answer is only the caller's own name",
            "POST /v1/disputes", "about the caller's own session, checked before anything is kept (the test above)");

    @Test
    void anIdempotencyKeyIsOnesOwn() throws Exception {
        TestCredit.grant(context, owner.user().id(), 50_000);
        TestCredit.grant(context, other.id(), 50_000);
        mayHost(owner.user().id());
        mayHost(other.id());
        var things = things(jdbc, owner.user().id());
        var uncovered = new ArrayList<String>();
        var wrong = new ArrayList<String>();
        for (var operation : operations()) {
            if (operation.admin()
                    || !parameters(operation, "header").contains("Idempotency-Key")
                    || MAKES_NOTHING.containsKey(operation.toString())) {
                continue;
            }
            // By a path with an id, a second person never gets past whose it is: AccessMatrixTests, for any key.
            if (operation.path().contains("{")) {
                assertThat(things).isNotEmpty();
                continue;
            }
            var body = MAKES.get(operation.toString());
            if (body == null) {
                uncovered.add(operation.toString());
                continue;
            }
            var idempotencyKey = UUID.randomUUID().toString();
            var first = send(operation, operation.path(), owner.user().bearer(), body, idempotencyKey);
            var made = new TreeSet<String>();
            var ids = UUIDS.matcher(first.getContentAsString());
            while (ids.find()) {
                made.add(ids.group());
            }
            if (first.getStatus() / 100 != 2 || made.isEmpty()) {
                wrong.add(operation + " made nothing for the owner, so the rest proves nothing: " + first.getStatus()
                        + " " + first.getContentAsString());
                continue;
            }
            var second = send(operation, operation.path(), other.bearer(), body, idempotencyKey);
            if (second.getStatus() >= 500
                    || made.stream().anyMatch(secondSays(second)::contains)
                    || second.getStatus() == 200 && first.getStatus() == 201) {
                wrong.add(operation + " replayed to another person: " + second.getStatus() + " "
                        + second.getContentAsString());
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(uncovered)
                .as("calls with an Idempotency-Key nothing here replays")
                .isEmpty();
    }

    private static String secondSays(MockHttpServletResponse response) throws Exception {
        return response.getContentAsString() + response.getHeader("Location");
    }

    /** Fields that are never the caller's to set, whatever the call; a value no thing of anyone's has. */
    private static ObjectNode smuggled(String id, String word) {
        var fields = JSON.createObjectNode();
        for (var name : List.of(
                "id",
                "userId",
                "renterId",
                "ownerId",
                "ownerUserId",
                "accountId",
                "adminId",
                "apiKeyId",
                "keyId",
                "createdBy",
                "threadOwnerId")) {
            fields.put(name, id);
        }
        for (var name : List.of(
                "role",
                "state",
                "status",
                "verdict",
                "resolution",
                "displayPrefix",
                "key",
                "keyHash",
                "objectKey",
                "digest",
                "createdVia",
                "errorCode",
                "displayName")) {
            fields.put(name, word);
        }
        for (var name : List.of(
                "balance",
                "balancePaise",
                "chargedPaise",
                "reservedPaise",
                "refundPaise",
                "earnedPaise",
                "version",
                "attempt")) {
            fields.put(name, 987_654_321);
        }
        for (var name : List.of("admin", "isAdmin", "verified", "approved", "banned", "active", "resolved")) {
            fields.put(name, true);
        }
        return fields;
    }

    /** What each of these is when a call takes a field of that name for real: read here, one at a time. */
    private static final Map<String, String> THE_CALLERS_OWN = Map.of(
            "POST /v1/notifications/read id", "which of the caller's notifications (another's: the test above)",
            "PATCH /v1/me displayName", "the caller's own name",
            "POST /v1/me/passkeys id", "the credential the caller's own device just made",
            "POST /v1/me/passkeys/proofs id", "the credential the caller's own device just used");

    @Test
    void aFieldThatIsntTheCallersToSetIsNeverTaken() throws Exception {
        var never = smuggled("", "").propertyNames();
        var takes = new ArrayList<String>();
        for (var operation : operations()) {
            if (operation.admin()) {
                continue;
            }
            for (var field : fields(operation).keySet()) {
                if (never.contains(field) && !THE_CALLERS_OWN.containsKey(operation + " " + field)) {
                    takes.add(operation + " " + field);
                }
            }
        }
        assertThat(takes)
                .as("bodies that take a field that is never the caller's to set")
                .isEmpty();

        // And sent anyway, where the call goes through: nothing of it is kept or said back.
        TestCredit.grant(context, owner.user().id(), 50_000);
        mayHost(owner.user().id());
        var id = UUID.randomUUID().toString();
        var word = "smuggled-" + UUID.randomUUID();
        var bodies = new TreeMap<>(MAKES);
        bodies.put("PATCH /v1/hosts/{id}", "{\"name\":\"renamed\"}");
        bodies.put("PATCH /v1/me", "{\"displayName\":\"A Person\"}");
        bodies.put(
                "POST /v1/support/tickets",
                "{\"topic\":\"account\",\"message\":\"hello there\",\"replyTo\":\"a@example.com\",\"elapsedMs\":5000}");
        bodies.put("PUT /v1/hosts/{id}/listing", AccessMatrixTests.BODIES.get("PUT /v1/hosts/{id}/listing"));
        bodies.put("PUT /v1/gpu-wait", "{\"gpuMemoryMb\":8000,\"maxPricePerHour\":1000}");
        bodies.put("PUT /v1/secrets/{name}", "{\"value\":\"a made-up token\"}");
        var wrong = new ArrayList<String>();
        for (var operation : operations()) {
            var right = bodies.get(operation.toString());
            if (right == null) {
                continue;
            }
            var sent = (ObjectNode) JSON.readTree(right);
            var taken = fields(operation).keySet();
            smuggled(id, word).properties().stream()
                    .filter(field -> !taken.contains(field.getKey()))
                    .forEach(field -> sent.set(field.getKey(), field.getValue()));
            var path = operation
                    .path()
                    .replace("{name}", "MY_TOKEN")
                    .replace("{id}", one("select id from hosts.hosts where owner_user_id = ? and removed_at is null"));
            var response = send(operation, path, owner.user().bearer(), sent.toString(), null);
            var said = response.getContentAsString();
            if (response.getStatus() / 100 != 2) {
                wrong.add(operation + " didn't go through, so it proves nothing: " + response.getStatus() + " " + said);
            }
            if (said.contains(id) || said.contains(word) || said.contains("987654321")) {
                wrong.add(operation + " took a field that isn't the caller's: " + said);
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(SecretScan.tablesContaining(jdbc, id, word)).isEmpty();
    }
}
