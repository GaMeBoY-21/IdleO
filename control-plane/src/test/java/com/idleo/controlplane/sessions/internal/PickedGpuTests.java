package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.TestHosts;
import com.idleo.controlplane.TestHosts.ConnectedHost;
import com.idleo.controlplane.TestUsers.TestUser;
import gpu.agent.v1.Session.SessionState;
import gpu.agent.v1.Session.SessionStatus;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Renting the GPU a renter picked (ADR 0087): that one at the price they saw, or a refusal; never another in its place. */
@ControlPlaneTest
class PickedGpuTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** A test host's 2 paise a minute, an hour. */
    private static final long PRICE = 120;

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    HostLosses losses;

    @Autowired
    PlatformTransactionManager transactionManager;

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

    private UUID listing(ConnectedHost host) {
        return jdbc.queryForObject("select listing_id from hosts.hosts where id = ?", UUID.class, host.id());
    }

    private UUID owner(ConnectedHost host) {
        return jdbc.queryForObject("select owner_user_id from hosts.hosts where id = ?", UUID.class, host.id());
    }

    private MvcResult rent(String bearer, UUID gpu, long price, String ifLost) throws Exception {
        return mvc.perform(post("/v1/sessions")
                        .header("Authorization", bearer)
                        .header("Idempotency-Key", "\"" + UUID.randomUUID() + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"templateId": "cuda-smoke-test", "maxSpendPaise": 10000, "gpu": "%s",
                                 "gpuPricePerHour": %d, "ifLost": "%s"}
                                """.formatted(gpu, price, ifLost)))
                .andReturn();
    }

    private static JsonNode body(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private static void refused(MvcResult result, String problem) throws Exception {
        assertThat(result.getResponse().getStatus()).as("%s", body(result)).isEqualTo(409);
        assertThat(body(result).get("type").asString()).endsWith(problem);
    }

    private List<String> listed(String bearer) throws Exception {
        var page = body(mvc.perform(get("/v1/gpus").param("limit", "100").header("Authorization", bearer))
                .andReturn());
        return page.get("gpus")
                .valueStream()
                .map(gpu -> gpu.get("id").asString())
                .toList();
    }

    @Test
    void ofTwoRentersAfterOneLaptopOneGetsItAndTheOtherIsToldItsGone() throws Exception {
        var host = bookings.host();
        bookings.host();
        var gpu = listing(host);
        var renters = List.of(bookings.renter(), bookings.renter());
        var together = new CountDownLatch(1);
        var results = new ArrayList<MvcResult>();
        try (var threads = Executors.newFixedThreadPool(2)) {
            var asked = renters.stream()
                    .map(renter -> threads.submit(() -> {
                        together.await();
                        return rent(renter.bearer(), gpu, PRICE, "move");
                    }))
                    .toList();
            together.countDown();
            for (var one : asked) {
                results.add(one.get());
            }
        }

        assertThat(results)
                .extracting(result -> result.getResponse().getStatus())
                .containsExactlyInAnyOrder(201, 409);
        for (var result : results) {
            if (result.getResponse().getStatus() == 201) {
                assertThat(body(result).get("state").asString()).isEqualTo("MATCHED");
                assertThat(body(result).get("hostId").asString())
                        .isEqualTo(host.id().toString());
                assertThat(body(result).get("pricePerHour").asLong()).isEqualTo(PRICE);
            } else {
                refused(result, "gpu-gone");
                assertThat(body(result).get("state").asString()).isEqualTo("in-use");
                assertThat(body(result).get("similar")).isNotEmpty();
            }
        }
        for (var renter : renters) {
            assertThat(jdbc.queryForObject(
                            "select count(*) from sessions.sessions where renter_id = ?", Integer.class, renter.id()))
                    .isLessThanOrEqualTo(1);
        }
        assertThat(jdbc.queryForObject(
                        "select count(*) from sessions.sessions where host_id = ? and state = 'MATCHED'",
                        Integer.class,
                        host.id()))
                .isEqualTo(1);
    }

    @Test
    void aChangedPriceIsRefusedWithTheNewOneAndNothingIsHeld() throws Exception {
        var host = bookings.host();
        var renter = bookings.renter();
        TestHosts.list(mvc, host.agent(), 3, 85);

        var result = rent(renter.bearer(), listing(host), PRICE, "move");

        refused(result, "gpu-price-changed");
        assertThat(body(result).get("pricePerHour").asLong()).isEqualTo(180);
        assertThat(jdbc.queryForObject(
                        "select count(*) from sessions.sessions where renter_id = ?", Integer.class, renter.id()))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "select count(*) from billing.reservations where user_id = ?", Integer.class, renter.id()))
                .isZero();
    }

    @Test
    void nobodyRentsTheirOwnLaptopOrSeesItInTheList() throws Exception {
        var host = bookings.host();
        var bearer = host.agent().bearer;

        assertThat(listed(bearer)).doesNotContain(listing(host).toString());
        assertThat(listed(bookings.renter().bearer())).contains(listing(host).toString());
        refused(rent(bearer, listing(host), PRICE, "move"), "own-gpu");
    }

    @Test
    void peopleWhoBlockedEachOtherNeverSeeOrGetTheOthersLaptop() throws Exception {
        for (var side : List.of("renter", "host")) {
            var host = bookings.host();
            var renter = bookings.renter();
            assertThat(listed(renter.bearer())).contains(listing(host).toString());
            block(renter, host, side);

            assertThat(listed(renter.bearer()))
                    .as("blocked by the %s", side)
                    .doesNotContain(listing(host).toString());
            refused(rent(renter.bearer(), listing(host), PRICE, "move"), "gpu-gone");
        }
    }

    private void block(TestUser renter, ConnectedHost host, String side) {
        var thread = UUID.randomUUID();
        var now = Timestamp.from(Instant.now());
        jdbc.update(
                "insert into messaging.threads (id, renter_id, host_id, opened_at, active_at) values (?, ?, ?, ?, ?)",
                thread,
                renter.id(),
                owner(host),
                now,
                now);
        jdbc.update("insert into messaging.blocks (thread_id, side, blocked_at) values (?, ?, ?)", thread, side, now);
    }

    @Test
    void aListingSaysNothingOfWhoseLaptopItIs() throws Exception {
        var host = bookings.host();
        jdbc.update("update hosts.hosts set name = 'Asha''s laptop' where id = ?", host.id());
        var owner = owner(host);
        var hidden = new ArrayList<String>(List.of(host.id().toString(), owner.toString(), "Asha"));
        jdbc.queryForMap("select email, username from identity.users where id = ?", owner)
                .values()
                .forEach(value -> hidden.add(String.valueOf(value)));
        hidden.addAll(
                jdbc.queryForList("select gpu_uuid from hosts.host_gpus where host_id = ?", String.class, host.id()));

        var renter = bookings.renter();
        var one = mvc.perform(get("/v1/gpus/" + listing(host)).header("Authorization", renter.bearer()))
                .andReturn()
                .getResponse();

        assertThat(one.getStatus()).isEqualTo(200);
        assertThat(JSON.readTree(one.getContentAsString()).propertyNames())
                .as("a new field here is one more thing every renter learns about a laptop")
                .containsExactlyInAnyOrder(
                        "id",
                        "model",
                        "gpuMemoryMb",
                        "state",
                        "pricePerHour",
                        "currency",
                        "speed",
                        "speedMeasuredOn",
                        "reliability",
                        "rating",
                        "ratings",
                        "downloadKbps",
                        "uploadKbps",
                        "cpu",
                        "cpuCores",
                        "memoryMb",
                        "jobMemoryMb",
                        "freeDiskMb",
                        "cuda",
                        "country",
                        "runs");
        assertThat(one.getContentAsString()).doesNotContain(hidden);
    }

    @Test
    void aLostLaptopsJobMovesOrStopsAsItsRenterChose() throws Exception {
        var moves = running("move");
        lose(moves.sessionId());
        assertThat(session(moves).get("state").asString()).isIn("REQUESTED", "MATCHED", "PROVISIONING", "RUNNING");
        assertThat(session(moves).get("attempt").asInt()).isEqualTo(2);
        assertThat(session(moves).get("maxPricePerHour").asLong())
                .as("never dearer")
                .isEqualTo(PRICE);

        var stops = running("stop");
        lose(stops.sessionId());
        assertThat(session(stops).get("state").asString()).isEqualTo("FAILED");
        assertThat(session(stops).get("attempt").asInt()).isEqualTo(1);
        assertThat(session(stops).get("errorCode").asString()).isEqualTo("host_lost_stopped");
        var saved = mvc.perform(get("/v1/sessions/" + stops.sessionId() + "/outputs")
                        .header("Authorization", stops.renter().bearer()))
                .andReturn();
        assertThat(body(saved).get("checkpoint").asBoolean()).isTrue();
        assertThat(body(saved)
                        .get("files")
                        .valueStream()
                        .map(file -> file.get("path").asString()))
                .contains("state.json");
    }

    private JsonNode session(TestBookings.Booked booked) throws Exception {
        return body(mvc.perform(get("/v1/sessions/" + booked.sessionId())
                        .header("Authorization", booked.renter().bearer()))
                .andReturn());
    }

    private void lose(UUID sessionId) {
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(status ->
                        assertThat(losses.lost(sessionId, "lease_lapsed")).isTrue());
    }

    /** A picked laptop's session, running, with one checkpoint saved. */
    private TestBookings.Booked running(String ifLost) throws Exception {
        var host = bookings.host();
        var renter = bookings.renter();
        var rented = rent(renter.bearer(), listing(host), PRICE, ifLost);
        assertThat(rented.getResponse().getStatus()).as("%s", body(rented)).isEqualTo(201);
        var sessionId = UUID.fromString(body(rented).get("id").asString());
        host.reply(bookings.offerFor(host, sessionId), true, TestBookings.ACCEPT);
        var envelope = host.awaitStart(TestBookings.WAIT);
        host.ack(envelope);
        var start = envelope.getStartSession();
        var status = com.idleo.controlplane.TestAgent.request()
                .setSessionStatus(SessionStatus.newBuilder()
                        .setSessionId(sessionId.toString())
                        .setAttempt(1)
                        .setState(SessionState.SESSION_STATE_RUNNING))
                .build();
        host.stream().send(status);
        host.stream()
                .await(
                        message -> message.hasAck()
                                && message.getAck().getAckedMessageId().equals(status.getMessageId()),
                        TestBookings.WAIT);
        var key = "sessions/%s/attempt-1/checkpoints/00000001/".formatted(sessionId);
        try (var s3 = TestS3.as(start.getCredentials().getAttemptGrant())) {
            TestS3.put(s3, key + "state.json", "{\"step\": 1}");
            TestS3.put(s3, key + "_COMPLETE", "{\"files\": [{\"path\": \"state.json\", \"size\": 11}]}");
        }
        return new TestBookings.Booked(host, renter, sessionId);
    }
}
