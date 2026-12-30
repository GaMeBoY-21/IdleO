package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.TestUsers.TestUser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Uploads as a client makes them (ADR 0019, ADR 0022): created with their files, each file's parts PUT straight to
 * storage over links asked for per file, then completed.
 */
public final class TestUploads {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private TestUploads() {}

    /** {@code POST /v1/uploads} of {@code files}, each path with its size, in order. */
    static ResultActions create(MockMvc mvc, TestUser user, String key, String name, Map<String, Long> files)
            throws Exception {
        var listed = files.entrySet().stream()
                .map(file -> Map.<String, Object>of("path", file.getKey(), "sizeBytes", file.getValue()))
                .toList();
        return mvc.perform(post("/v1/uploads")
                .header("Authorization", user.bearer())
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("name", name, "files", listed))));
    }

    /** A ready upload of one file made for support ({@code purpose} support), as the Contact form makes it; its id. */
    public static UUID forSupport(MockMvc mvc, TestUser user, String filename, byte[] content) throws Exception {
        var upload = JSON.readTree(mvc.perform(post("/v1/uploads")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "name",
                                filename,
                                "purpose",
                                "support",
                                "files",
                                List.of(Map.of("path", filename, "sizeBytes", content.length))))))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
        var id = upload.at("/upload/id").asString();
        complete(mvc, user, id, Map.of(filename, putFile(mvc, user, upload, filename, content)))
                .andExpect(status().isOk());
        return UUID.fromString(id);
    }

    /** A new pending upload of {@code files}; its body. */
    static JsonNode created(MockMvc mvc, TestUser user, String name, Map<String, Long> files) throws Exception {
        return JSON.readTree(create(mvc, user, UUID.randomUUID().toString(), name, files)
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    /** {@code POST /v1/uploads/{id}/part-urls} for one file. */
    static ResultActions links(MockMvc mvc, TestUser user, String id, String path, List<Integer> numbers)
            throws Exception {
        return mvc.perform(post("/v1/uploads/" + id + "/part-urls")
                .header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("path", path, "partNumbers", numbers))));
    }

    /** PUTs each slice of {@code content} as a part of the file at {@code path}, as a browser would; the ETags. */
    static List<Map<String, Object>> putFile(MockMvc mvc, TestUser user, JsonNode upload, String path, byte[] content)
            throws Exception {
        var id = upload.at("/upload/id").asString();
        long partSize = upload.at("/upload/partSizeBytes").asLong();
        int count = (int) ((content.length + partSize - 1) / partSize);
        var parts = new ArrayList<Map<String, Object>>();
        if (count == 0) {
            return parts;
        }
        var links = JSON.readTree(links(
                        mvc,
                        user,
                        id,
                        path,
                        IntStream.rangeClosed(1, count).boxed().toList())
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
        for (var part : links.get("parts")) {
            int number = part.get("number").asInt();
            int from = (int) ((number - 1) * partSize);
            int to = (int) Math.min(content.length, number * partSize);
            var response = HTTP.send(
                    HttpRequest.newBuilder(URI.create(part.get("url").asString()))
                            .PUT(HttpRequest.BodyPublishers.ofByteArray(content, from, to - from))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            parts.add(Map.of(
                    "number",
                    number,
                    "etag",
                    response.headers().firstValue("ETag").orElseThrow()));
        }
        return parts;
    }

    /** {@code POST /v1/uploads/{id}/complete} for each file named, with its parts. */
    static ResultActions complete(MockMvc mvc, TestUser user, String id, Map<String, List<Map<String, Object>>> files)
            throws Exception {
        var listed = files.entrySet().stream()
                .map(file -> Map.<String, Object>of("path", file.getKey(), "parts", file.getValue()))
                .toList();
        return mvc.perform(post("/v1/uploads/" + id + "/complete")
                .header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("files", listed))));
    }

    /** A new pending upload of one file in pieces (ADR 0104); its body. */
    static JsonNode inPieces(MockMvc mvc, TestUser user, String filename, long sizeBytes) throws Exception {
        return JSON.readTree(mvc.perform(post("/v1/uploads")
                        .header("Authorization", user.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of(
                                "name",
                                filename,
                                "layout",
                                "pieces",
                                "files",
                                List.of(Map.of("path", filename, "sizeBytes", sizeBytes))))))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    /** {@code POST /v1/uploads/{id}/piece-urls} for one piece. */
    static ResultActions pieceLink(MockMvc mvc, TestUser user, String id, String path, int number, long bytes)
            throws Exception {
        return mvc.perform(post("/v1/uploads/" + id + "/piece-urls")
                .header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(
                        Map.of("pieces", List.of(Map.of("path", path, "number", number, "storedBytes", bytes))))));
    }

    /** Where to PUT one piece. */
    static String pieceUrl(MockMvc mvc, TestUser user, String id, String path, int number, long bytes)
            throws Exception {
        return JSON.readTree(pieceLink(mvc, user, id, path, number, bytes)
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .at("/pieces/0/url")
                .asString();
    }

    /** PUTs {@code body} to a piece's link; storage's status. */
    static int put(String url, byte[] body) throws Exception {
        return HTTP.send(
                        HttpRequest.newBuilder(URI.create(url))
                                .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                                .build(),
                        HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    /** {@code POST /v1/uploads/{id}/pieces}: that this piece, {@code body}, is in storage. */
    static ResultActions record(MockMvc mvc, TestUser user, String id, String path, int number, byte[] body)
            throws Exception {
        var sha256 =
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        return mvc.perform(post("/v1/uploads/" + id + "/pieces")
                .header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of(
                        "pieces",
                        List.of(Map.of(
                                "path",
                                path,
                                "number",
                                number,
                                "originalBytes",
                                body.length,
                                "storedBytes",
                                body.length,
                                "sha256",
                                sha256,
                                "encoding",
                                "plain"))))));
    }

    /** Sends piece {@code number} of {@code content}, as a browser would: signed, PUT, recorded. */
    static void sendPiece(MockMvc mvc, TestUser user, JsonNode upload, int number, byte[] content) throws Exception {
        var id = upload.at("/upload/id").asString();
        var path = upload.at("/files/0/path").asString();
        var piece = piece(upload, number, content);
        assertThat(put(pieceUrl(mvc, user, id, path, number, piece.length), piece))
                .isEqualTo(200);
        record(mvc, user, id, path, number, piece).andExpect(status().isOk());
    }

    /** The bytes of {@code content} that piece {@code number} holds. */
    static byte[] piece(JsonNode upload, int number, byte[] content) {
        int size = upload.at("/upload/pieceSizeBytes").asInt();
        return Arrays.copyOfRange(content, (number - 1) * size, Math.min(content.length, number * size));
    }

    /** A ready upload named {@code name} of {@code files}, each path with its contents; its id. */
    static UUID readyFolder(MockMvc mvc, TestUser user, String name, Map<String, byte[]> files) throws Exception {
        var sizes = new LinkedHashMap<String, Long>();
        files.forEach((path, content) -> sizes.put(path, (long) content.length));
        var upload = created(mvc, user, name, sizes);
        var parts = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var file : files.entrySet()) {
            parts.put(file.getKey(), putFile(mvc, user, upload, file.getKey(), file.getValue()));
        }
        var id = upload.at("/upload/id").asString();
        complete(mvc, user, id, parts).andExpect(status().isOk());
        return UUID.fromString(id);
    }

    /** A ready upload of one file, {@code content} named {@code filename}; its id. */
    static UUID ready(MockMvc mvc, TestUser user, String filename, byte[] content) throws Exception {
        return readyFolder(mvc, user, filename, Map.of(filename, content));
    }

    static UUID ready(MockMvc mvc, TestUser user, String filename, String content) throws Exception {
        return ready(mvc, user, filename, content.getBytes(StandardCharsets.UTF_8));
    }
}
