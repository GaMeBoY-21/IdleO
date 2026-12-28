package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.EventStreams;
import com.idleo.controlplane.TestUsers;
import gpu.agent.v1.Session.OfferDeclineReason;
import java.time.Duration;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What an API key may do to a booking (ADR 0088): spend its monthly limit and no more, and follow it only while it works. */
@ControlPlaneTest
class BookingKeysTests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @LocalGrpcServerPort
    int grpcPort;

    private TestBookings bookings;
    private TestUsers.TestUser renter;

    @BeforeEach
    void aRenterWithCredit() throws Exception {
        bookings = new TestBookings(mvc, context, jdbc, grpcPort);
        renter = bookings.renter();
    }

    @AfterEach
    void disconnect() {
        bookings.close();
    }

    private JsonNode key(String fields) throws Exception {
        return JSON.readTree(mvc.perform(post("/v1/api-keys")
                        .header("Authorization", renter.bearer())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"a key\",\"scope\":\"full\"" + fields + "}"))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString());
    }

    private ResultActions book(String bearer, long maxSpend) throws Exception {
        return mvc.perform(post("/v1/sessions")
                .header("Authorization", bearer)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                // A price no test's laptop lists at: it ends by itself, having found no laptop.
                .content("{\"templateId\":\"cuda-smoke-test\",\"maxPricePaisePerMin\":1,\"maxSpendPaise\":" + maxSpend
                        + "}"));
    }

    @Test
    void aKeyBooksUpToItsMonthlyLimitAndNoFurther() throws Exception {
        var bearer = "Bearer " + key(",\"monthlyLimit\":1000").get("key").asString();
        // Offered to a laptop and not answered, so it's still going while the rest is asked.
        var host = bookings.host();
        var first = bookings.book(new TestUsers.TestUser(bearer, renter.id()), 5, 600);
        bookings.offerFor(host, first);

        // 400 left, and a session may cost all it asks for.
        book(bearer, 401)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("/problems/key-limit-reached"));
        book(bearer, 400).andExpect(status().isCreated());
        // The limit is this key's alone: its owner, and another key of theirs, still book.
        book(renter.bearer(), 900).andExpect(status().isCreated());
        book("Bearer " + key("").get("key").asString(), 900).andExpect(status().isCreated());

        // A session that never ran cost nothing, so what it held back can be spent.
        mvc.perform(post("/v1/sessions/" + first + "/cancel").header("Authorization", bearer))
                .andExpect(status().is2xxSuccessful());
        book(bearer, 600).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject(
                        "select count(*) from sessions.sessions where renter_id = ? and api_key_id is not null",
                        Integer.class,
                        renter.id()))
                .isEqualTo(4);
    }

    @Test
    void aStreamEndsWithinAMinuteOfItsKeysRevoking() throws Exception {
        var made = key("");
        var bearer = "Bearer " + made.get("key").asString();
        var host = bookings.host();
        var session = bookings.book(renter);
        host.reply(bookings.offerFor(host, session), true, OfferDeclineReason.OFFER_DECLINE_REASON_UNSPECIFIED);
        host.ack(host.awaitStart(TestBookings.WAIT));
        var streams = new org.springframework.test.web.servlet.MvcResult[2];
        var paths = new String[] {"/v1/sessions/" + session + "/events", "/v1/messages/events"};
        for (int n = 0; n < paths.length; n++) {
            streams[n] = mvc.perform(
                            get(paths[n]).header("Authorization", bearer).accept(MediaType.TEXT_EVENT_STREAM))
                    .andExpect(request().asyncStarted())
                    .andReturn();
        }
        // Longer than the check (a second here, twenty in production): a key that works keeps its streams.
        Thread.sleep(2_500);
        for (var stream : streams) {
            assertThat(ended(stream)).isFalse();
        }

        mvc.perform(delete("/v1/api-keys/" + made.get("id").asString()).header("Authorization", renter.bearer()))
                .andExpect(status().is2xxSuccessful());
        var deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        for (int n = 0; n < paths.length; n++) {
            while (!ended(streams[n])) {
                assertThat(System.nanoTime()).as(paths[n] + " ended").isLessThan(deadline);
                Thread.sleep(50);
            }
        }
        // And nothing more is said on them.
        var said = EventStreams.events(streams[0]).size();
        mvc.perform(post("/v1/sessions/" + session + "/cancel").header("Authorization", renter.bearer()));
        Thread.sleep(1_500);
        assertThat(EventStreams.events(streams[0])).hasSize(said);
    }

    private static boolean ended(org.springframework.test.web.servlet.MvcResult stream) {
        try {
            stream.getAsyncResult(0);
            return true;
        } catch (IllegalStateException stillOpen) {
            return false;
        }
    }
}
