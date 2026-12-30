package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestAgent;
import com.idleo.controlplane.TestStorageConfiguration;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import gpu.agent.v1.AgentGateway.OpenStreamResponse;
import gpu.agent.v1.Session.InputPiece;
import gpu.agent.v1.Session.RunningSession;
import gpu.agent.v1.Session.SessionState;
import gpu.agent.v1.Telemetry.Heartbeat;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * Renting while the files are still going up (ADR 0104): booked once enough has arrived, the laptop told of each piece
 * as it lands, and an upload or a download that stops frees what it should without charging anyone.
 */
@ControlPlaneTest
class PiecesSessionTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MIB = 1 << 20;

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    StorageProperties storage;

    @Autowired
    UploadPurges purges;

    @LocalGrpcServerPort
    int grpcPort;

    private TestBookings bookings;

    @BeforeEach
    void bookings() {
        bookings = new TestBookings(mvc, context, jdbc, grpcPort);
    }

    @AfterEach
    void disconnect() {
        bookings.close();
    }

    /** Two and a half MiB: three pieces of the tests' MiB. */
    private static byte[] threePieces() {
        var content = new byte[5 * MIB / 2];
        new Random(7).nextBytes(content);
        return content;
    }

    private static String echo(String uploadId) {
        return JSON.writeValueAsString(Map.of(
                "templateId",
                "echo-input",
                "params",
                Map.of("greeting", "hi"),
                "inputs",
                Map.of("file", Map.of("uploadId", uploadId)),
                "maxPricePaisePerMin",
                5,
                "maxSpendPaise",
                10_000));
    }

    private ResultActions send(TestUser renter, String path, String body) throws Exception {
        return mvc.perform(post(path)
                .header("Authorization", renter.bearer())
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private UUID book(TestUser renter, String uploadId) throws Exception {
        return UUID.fromString(JSON.readTree(send(renter, "/v1/sessions", echo(uploadId))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("id")
                .asString());
    }

    private static List<Integer> numbers(List<InputPiece> pieces) {
        return pieces.stream().map(InputPiece::getNumber).toList();
    }

    private List<String> stored(String uploadId) {
        try (var s3 = TestS3.root(storage)) {
            return s3
                    .listObjectsV2(request ->
                            request.bucket(TestStorageConfiguration.BUCKET).prefix("uploads/" + uploadId + "/"))
                    .contents()
                    .stream()
                    .map(object -> object.key())
                    .toList();
        }
    }

    /** As if the upload and the booking had been made {@code ago} earlier, and nothing had happened since. */
    private void quietFor(Duration ago, String uploadId, UUID sessionId) {
        var seconds = ago.toSeconds();
        jdbc.update(
                "update sessions.uploads set created_at = created_at - make_interval(secs => ?) where id = ?::uuid",
                seconds,
                uploadId);
        jdbc.update(
                "update sessions.upload_pieces set arrived_at = arrived_at - make_interval(secs => ?)"
                        + " where upload_id = ?::uuid",
                seconds,
                uploadId);
        jdbc.update(
                "update sessions.sessions set created_at = ? where id = ?",
                Timestamp.from(clock.instant().minus(ago)),
                sessionId);
    }

    @Test
    void itIsRentedWhileItsFilesArriveAndItsLaptopIsToldOfEachPieceAsItLands() throws Exception {
        var host = bookings.hostTakingPieces();
        var renter = bookings.renter();
        var content = threePieces();
        var upload = TestUploads.inPieces(mvc, renter, "data.bin", content.length);
        var id = upload.at("/upload/id").asString();
        assertThat(upload.at("/files/0/pieceCount").asInt()).isEqualTo(3);

        // Nothing has arrived, so there's no speed to go by, and nothing to rent yet.
        send(renter, "/v1/session-quotes", echo(id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.arriving").exists())
                .andExpect(jsonPath("$.arriving.opensInSeconds").doesNotExist());
        send(renter, "/v1/sessions", echo(id))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/upload-not-ready"));

        TestUploads.sendPiece(mvc, renter, upload, 1, content);
        send(renter, "/v1/session-quotes", echo(id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.arriving.opensInSeconds").value(0));
        var session = book(renter, id);
        host.reply(bookings.offerFor(host, session), true, TestBookings.ACCEPT);
        var envelope = host.awaitStart(TestBookings.WAIT);
        host.ack(envelope);
        var start = envelope.getStartSession();
        assertThat(start.getInputs(0).getPieceBytes()).isEqualTo(MIB);
        assertThat(start.getInputs(0).getSizeBytes()).isEqualTo(content.length);
        assertThat(start.getPiecesList()).hasSize(1);
        assertThat(numbers(start.getPieces(0).getPiecesList())).containsExactly(1);
        try (var s3 = TestS3.as(start.getCredentials().getReadGrant())) {
            var key = "uploads/" + id + "/pieces/data.bin/00001";
            assertThat(s3.getObjectAsBytes(
                                    request -> request.bucket(storage.bucket()).key(key))
                            .asByteArray())
                    .isEqualTo(TestUploads.piece(upload, 1, content));
        }

        // Storage takes exactly as many bytes as the link was signed for.
        var second = TestUploads.piece(upload, 2, content);
        var url = TestUploads.pieceUrl(mvc, renter, id, "data.bin", 2, second.length);
        assertThat(TestUploads.put(url, new byte[second.length + 1])).isEqualTo(403);
        assertThat(TestUploads.put(url, new byte[second.length - 1])).isEqualTo(403);

        TestUploads.sendPiece(mvc, renter, upload, 2, content);
        var told = host.stream().await(OpenStreamResponse::hasInputPieces, TestBookings.WAIT);
        assertThat(told.getInputPieces().getSessionId()).isEqualTo(session.toString());
        assertThat(numbers(told.getInputPieces().getFiles(0).getPiecesList())).contains(2);
        host.ack(told);
        TestUploads.sendPiece(mvc, renter, upload, 3, content);
        var last = host.stream()
                .await(
                        message -> message.hasInputPieces()
                                && numbers(message.getInputPieces().getFiles(0).getPiecesList())
                                        .contains(3),
                        TestBookings.WAIT);
        host.ack(last);
        mvc.perform(get("/v1/uploads/" + id).header("Authorization", renter.bearer()))
                .andExpect(jsonPath("$.upload.status").value("ready"));
    }

    @Test
    void anUploadThatStopsEndsTheSessionWithNothingChargedAndNothingAgainstTheLaptop() throws Exception {
        var host = bookings.hostTakingPieces();
        var renter = bookings.renter();
        var content = threePieces();
        var upload = TestUploads.inPieces(mvc, renter, "data.bin", content.length);
        var id = upload.at("/upload/id").asString();
        TestUploads.sendPiece(mvc, renter, upload, 1, content);
        var session = book(renter, id);
        host.reply(bookings.offerFor(host, session), true, TestBookings.ACCEPT);
        host.ack(host.awaitStart(TestBookings.WAIT));

        quietFor(Duration.ofSeconds(150), id, session);

        var ended = bookings.awaitState(renter, session, "CANCELLED");
        var events = ended.get("events");
        assertThat(events.get(events.size() - 1).get("reason").asString()).isEqualTo("upload_stalled");
        assertThat(ended.get("accruedPaise").asLong()).isZero();
        bookings.awaitHoldReleased(session);
        host.stream().await(OpenStreamResponse::hasStopSession, TestBookings.WAIT);
        assertThat(jdbc.queryForObject(
                        "select count(*) from sessions.attempts where session_id = ? and lost_reason is not null",
                        Integer.class,
                        session))
                .as("nothing the laptop's score reads")
                .isZero();
        assertThat(stored(id)).as("its pieces stay, so it can carry on").hasSize(1);

        // The laptop is free for the next renter.
        var next = bookings.renter();
        var booked = book(next, TestUploads.ready(mvc, next, "a.txt", "a").toString());
        host.reply(bookings.offerFor(host, booked), true, TestBookings.ACCEPT);
    }

    @Test
    void aLaptopThatStopsCopyingLosesTheSessionAndItMovesOnWithWhatHasArrived() throws Exception {
        var first = bookings.hostTakingPieces();
        var renter = bookings.renter();
        var content = threePieces();
        var upload = TestUploads.inPieces(mvc, renter, "data.bin", content.length);
        var id = upload.at("/upload/id").asString();
        TestUploads.sendPiece(mvc, renter, upload, 1, content);
        TestUploads.sendPiece(mvc, renter, upload, 2, content);
        var session = book(renter, id);
        first.reply(bookings.offerFor(first, session), true, TestBookings.ACCEPT);
        first.ack(first.awaitStart(TestBookings.WAIT));
        // It says it has begun, then nothing more.
        first.stream()
                .send(TestAgent.request()
                        .setHeartbeat(Heartbeat.newBuilder()
                                .addSessions(RunningSession.newBuilder()
                                        .setSessionId(session.toString())
                                        .setAttempt(1)
                                        .setState(SessionState.SESSION_STATE_PREPARING)
                                        .setStagedBytes(1)))
                        .build());

        var second = bookings.hostTakingPieces();
        second.reply(bookings.offerFor(second, session), true, TestBookings.ACCEPT);
        var start = second.awaitStart(TestBookings.WAIT).getStartSession();

        assertThat(start.getAttempt()).isEqualTo(2);
        assertThat(numbers(start.getPieces(0).getPiecesList())).containsExactly(1, 2);
        assertThat(jdbc.queryForObject(
                        "select lost_reason from sessions.attempts where session_id = ? and attempt = 1",
                        String.class,
                        session))
                .isEqualTo("download_stalled");
        assertThat(bookings.session(renter, session).get("accruedPaise").asLong())
                .isZero();
    }

    @Test
    void anAppThatCantCopyWhileTheyUploadIsNeverOfferedThem() throws Exception {
        var old = bookings.host();
        var renter = bookings.renter();
        var upload = TestUploads.inPieces(mvc, renter, "data.txt", 5);
        TestUploads.sendPiece(mvc, renter, upload, 1, "hello".getBytes());
        var id = upload.at("/upload/id").asString();

        // With no other laptop there's none to take it: the old one isn't asked.
        var only = book(renter, id);
        assertThat(old.nextOffer(Duration.ofSeconds(2))).isEmpty();
        assertThat(bookings.session(renter, only).get("state").asString()).isEqualTo("NO_HOST_FREE");

        var current = bookings.hostTakingPieces();
        var session = book(renter, id);
        current.reply(bookings.offerFor(current, session), true, TestBookings.ACCEPT);
        assertThat(old.nextOffer(Duration.ofSeconds(1))).isEmpty();
    }

    @Test
    void anotherRenterCanDoNothingWithAnUnfinishedUpload() throws Exception {
        var renter = bookings.renter();
        var other = TestUsers.signUp(mvc);
        var content = threePieces();
        var upload = TestUploads.inPieces(mvc, renter, "data.bin", content.length);
        var id = upload.at("/upload/id").asString();
        TestUploads.sendPiece(mvc, renter, upload, 1, content);

        mvc.perform(get("/v1/uploads/" + id).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());
        TestUploads.pieceLink(mvc, other, id, "data.bin", 2, MIB).andExpect(status().isNotFound());
        TestUploads.record(mvc, other, id, "data.bin", 2, TestUploads.piece(upload, 2, content))
                .andExpect(status().isNotFound());
        send(other, "/v1/sessions", echo(id)).andExpect(status().isNotFound());
        send(other, "/v1/session-quotes", echo(id)).andExpect(status().isNotFound());
        mvc.perform(delete("/v1/uploads/" + id).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/v1/uploads").header("Authorization", other.bearer()))
                .andExpect(jsonPath("$.uploads").isEmpty());
        assertThat(stored(id)).hasSize(1);
    }

    @Test
    void deletingAnUnfinishedUploadLeavesNoPieceEvenOneSentAfterwards() throws Exception {
        var renter = bookings.renter();
        var content = threePieces();
        var upload = TestUploads.inPieces(mvc, renter, "data.bin", content.length);
        var id = upload.at("/upload/id").asString();
        TestUploads.sendPiece(mvc, renter, upload, 1, content);
        var second = TestUploads.piece(upload, 2, content);
        var signedBefore = TestUploads.pieceUrl(mvc, renter, id, "data.bin", 2, second.length);

        mvc.perform(delete("/v1/uploads/" + id).header("Authorization", renter.bearer()))
                .andExpect(status().isNoContent());
        assertThat(stored(id)).isEmpty();

        assertThat(TestUploads.put(signedBefore, second)).isEqualTo(200);
        assertThat(stored(id)).hasSize(1);
        purges.purge(clock.instant().plus(Duration.ofHours(2)));
        assertThat(stored(id)).isEmpty();
    }
}
