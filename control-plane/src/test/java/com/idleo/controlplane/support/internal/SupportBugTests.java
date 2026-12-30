package com.idleo.controlplane.support.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.PersonalData;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import com.idleo.controlplane.sessions.internal.TestUploads;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bug reports with screenshots (ADR 0106), seen from outside: what is kept of a report and its files, who can read it,
 * what an admin's decision does to the people who reported it, and what export and erasure reach.
 */
@ControlPlaneTest
class SupportBugTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    List<PersonalData> personalData;

    @Autowired
    Attachments attachments;

    private JsonNode send(MockHttpServletRequestBuilder request, @Nullable Object body, int expected) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body));
        }
        var response = mvc.perform(request)
                .andExpect(status().is(expected))
                .andReturn()
                .getResponse();
        var content = response.getContentAsString();
        return JSON.readTree(content.isEmpty() ? "{}" : content);
    }

    private Map<String, Object> report(String subject, List<UUID> files) {
        return Map.of(
                "topic",
                "bug",
                "message",
                "The button does nothing when I press it.",
                "subject",
                subject,
                "replyTo",
                "reporter@example.com",
                "elapsedMs",
                9000,
                "attachments",
                files,
                "bug",
                Map.of(
                        "stops",
                        "blocked",
                        "expected",
                        "A session starts.",
                        "context",
                        Map.of(
                                "page",
                                "/sessions/0190b3a2-7c1e-7d3a-9f10-2b4c5d6e7f80/?token=secret#top",
                                "site",
                                "app",
                                "browser",
                                "Firefox 140",
                                "errorType",
                                "/problems/internal-error",
                                "traceId",
                                "not a trace")));
    }

    private UUID open(TestUser user, Map<String, Object> report) throws Exception {
        var opened = send(post("/v1/support/tickets").header("Authorization", user.bearer()), report, 202);
        return UUID.fromString(opened.get("id").asString());
    }

    private static byte[] png(int width, int height) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return bytes.toByteArray();
    }

    /** A small PNG whose header claims {@code side} by {@code side} pixels. */
    private static byte[] claiming(int side) throws Exception {
        var bytes = png(1, 1);
        var header = ByteBuffer.wrap(bytes);
        header.putInt(16, side).putInt(20, side);
        var crc = new CRC32();
        crc.update(bytes, 12, 17);
        header.putInt(29, (int) crc.getValue());
        return bytes;
    }

    @Test
    void aReportKeepsWhatWasSaidAndACleanedPictureAndNoIdOrQuery() throws Exception {
        var user = TestUsers.signUp(mvc);
        var picture = new ByteArrayOutputStream();
        picture.write(png(40, 30));
        picture.write("HIDDEN-AFTER-THE-PICTURE".getBytes(StandardCharsets.UTF_8));
        var upload = TestUploads.forSupport(mvc, user, "shot.jpeg", picture.toByteArray());

        var id = open(user, report("Start does nothing", List.of(upload)));

        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        var bug = send(admin.as(get("/admin/v1/bugs/" + id)), null, 200);
        assertThat(bug.get("title").asString()).isEqualTo("Start does nothing");
        assertThat(bug.get("severity").asString()).isEqualTo("critical");
        assertThat(bug.at("/context/page").asString()).isEqualTo("/sessions/:id/");
        assertThat(bug.at("/context/traceId").isNull()
                        || bug.at("/context/traceId").isMissingNode())
                .isTrue();

        // Named for what it is, served only as a download, and written anew.
        var file = bug.at("/attachments/0");
        assertThat(file.get("name").asString()).isEqualTo("shot.png");
        var link = send(
                admin.as(get("/admin/v1/bugs/" + id + "/attachments/"
                        + file.get("id").asString())),
                null,
                200);
        var downloaded = HTTP.send(
                HttpRequest.newBuilder(URI.create(link.get("url").asString())).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(downloaded.headers().firstValue("Content-Disposition").orElseThrow())
                .startsWith("attachment;");
        assertThat(new String(downloaded.body(), StandardCharsets.ISO_8859_1))
                .startsWith("\u0089PNG")
                .doesNotContain("HIDDEN");

        var mine = send(get("/v1/support/tickets/" + id).header("Authorization", user.bearer()), null, 200);
        assertThat(mine.at("/ticket/progress").asString()).isEqualTo("received");
        assertThat(mine.at("/messages/0/attachments/0/name").asString()).isEqualTo("shot.png");

        // Another person finds neither the ticket nor its file.
        var other = TestUsers.signUp(mvc);
        var theirs = "/v1/support/tickets/" + id;
        send(get(theirs).header("Authorization", other.bearer()), null, 404);
        send(
                get(theirs + "/attachments/" + file.get("id").asString()).header("Authorization", other.bearer()),
                null,
                404);
    }

    @Test
    void aFileThatIsntWhatWeTakeIsRefusedAndNothingIsSaved() throws Exception {
        var user = TestUsers.signUp(mvc);
        var disguised = TestUploads.forSupport(mvc, user, "shot.png", new byte[] {'P', 'K', 3, 4, 0, 0, 9});
        var huge = TestUploads.forSupport(mvc, user, "wide.png", claiming(40_000));

        for (var upload : List.of(disguised, huge)) {
            send(
                    post("/v1/support/tickets").header("Authorization", user.bearer()),
                    report("Refused", List.of(upload)),
                    400);
        }
        assertThat(jdbc.queryForObject("select count(*) from support.tickets where user_id = ?", Long.class, user.id()))
                .isZero();
    }

    @Test
    void aSecurityReportIsThereOnlyForTheOwnerAndTrustAndSafety() throws Exception {
        var opened = send(
                post("/v1/support/tickets"),
                Map.of(
                        "topic",
                        "security",
                        "message",
                        "I can read another account.",
                        "replyTo",
                        "finder@example.com",
                        "elapsedMs",
                        9000),
                202);
        var id = opened.get("id").asString();

        var support = TestAdmins.signIn(mvc, jdbc, clock);
        jdbc.update("update identity.admin_role_grants set role_id = 'support' where user_id = ?", support.id());
        send(support.as(get("/admin/v1/tickets/" + id)), null, 404);
        send(
                support.as(post("/admin/v1/tickets/" + id + "/answer")),
                Map.of("message", "Hello.", "status", "waiting"),
                404);
        send(support.as(get("/admin/v1/notes").param("subject", "ticket").param("id", id)), null, 404);
        assertThat(send(support.as(get("/admin/v1/tickets?topic=security")), null, 200)
                        .get("tickets")
                        .size())
                .isZero();

        var owner = TestAdmins.signIn(mvc, jdbc, clock);
        send(owner.as(get("/admin/v1/tickets/" + id)), null, 200);
        // From someone without an account: a note can still be kept on it.
        send(
                owner.as(post("/admin/v1/notes")),
                Map.of(
                        "subject",
                        "ticket",
                        "id",
                        id,
                        "body",
                        "Reproduced.",
                        "pinned",
                        false,
                        "openInvestigation",
                        false),
                200);
    }

    @Test
    void fixingTheMainReportFixesItForEveryoneWhoReportedIt() throws Exception {
        var first = TestUsers.signUp(mvc);
        var second = TestUsers.signUp(mvc);
        var main = open(first, report("Start stays grey forever", List.of()));
        var again = open(second, report("Start stays grey forever too", List.of()));

        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        var likely = send(admin.as(get("/admin/v1/bugs/" + again)), null, 200).get("likely");
        assertThat(likely.toString()).contains(main.toString());

        send(
                admin.as(post("/admin/v1/bugs/" + again)),
                Map.of("severity", "major", "state", "duplicate", "duplicateOf", main),
                200);
        // A fix names the release that takes it.
        send(admin.as(post("/admin/v1/bugs/" + main)), Map.of("severity", "critical", "state", "fixed"), 400);
        send(
                admin.as(post("/admin/v1/bugs/" + main)),
                Map.of("severity", "critical", "state", "fixed", "fixedIn", "2026.12.31"),
                200);

        for (var person : List.of(Map.entry(first, main), Map.entry(second, again))) {
            var thread = send(
                    get("/v1/support/tickets/" + person.getValue())
                            .header("Authorization", person.getKey().bearer()),
                    null,
                    200);
            assertThat(thread.at("/ticket/progress").asString()).isEqualTo("fixed");
            assertThat(thread.at("/ticket/status").asString()).isEqualTo("resolved");
        }
    }

    @Test
    void exportListsWhatWasSentAndErasureRemovesItAndItsFiles() throws Exception {
        var user = TestUsers.signUp(mvc);
        var log = TestUploads.forSupport(mvc, user, "agent.log", "started\nstopped\n".getBytes(StandardCharsets.UTF_8));
        var id = open(user, report("My own words", List.of(log)));
        var support = personalData.stream()
                .filter(module -> module.module().equals("support"))
                .findFirst()
                .orElseThrow();

        assertThat(JSON.writeValueAsString(support.export(user.id())))
                .contains("My own words", "A session starts.", "agent.txt");

        support.erase(user.id(), PersonalData.ErasureStep.DELETE_RECORDS);
        attachments.sweep();

        assertThat(JSON.writeValueAsString(support.export(user.id())))
                .doesNotContain("My own words", "A session starts.", "agent.txt");
        assertThat(jdbc.queryForObject(
                        "select count(*) from support.dead_objects where object_key like ?",
                        Long.class,
                        "support/" + id + "/%"))
                .isZero();
        assertThat(jdbc.queryForObject("select title from support.bugs where ticket_id = ?", String.class, id))
                .isEmpty();
    }
}
