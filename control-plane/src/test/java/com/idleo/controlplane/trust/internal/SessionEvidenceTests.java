package com.idleo.controlplane.trust.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestAgent;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.metering.ChargedMinutes;
import com.idleo.controlplane.sessions.SessionOutcomes;
import com.idleo.controlplane.sessions.SessionSettled;
import com.idleo.controlplane.sessions.SessionTraces;
import com.idleo.controlplane.sessions.SessionTraces.Received;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * What says that a job ran (ADR 0093), kept apart from its charge: what storage received and what the laptop said are written
 * down once, two patterns open an item about the laptop for a person, and nothing about money or the renter moves.
 */
@ControlPlaneTest
class SessionEvidenceTests {

    private static final Received NOTHING = new Received(0, 0, null, null);
    private static final Instant ARRIVED = Instant.parse("2026-12-28T09:30:00Z");
    private static final Received SOMETHING = new Received(3, 4_096, ARRIVED, ARRIVED.plusSeconds(600));

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JdbcClient client;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    SessionOutcomes realOutcomes;

    @Autowired
    AbuseReviews reviews;

    @Autowired
    MutableClock clock;

    @LocalGrpcServerPort
    int grpcPort;

    private final SessionTraces traces = mock(SessionTraces.class);
    private final ChargedMinutes minutes = mock(ChargedMinutes.class);

    private TestUser renter;
    private UUID hostId;

    @BeforeEach
    void setUp() throws Exception {
        renter = TestUsers.signUp(mvc);
        hostId = TestAgent.enrol(mvc, grpcPort).hostId;
    }

    @AfterEach
    void tearDown() {
        clock.reset();
    }

    private UUID session() {
        var id = UUID.randomUUID();
        var now = Timestamp.from(clock.instant());
        jdbc.update(
                "insert into sessions.sessions (id, renter_id, host_id, type, state, attempt, template_id, image_digest,"
                        + " vram_needed_mb, max_price_paise_per_min, price_paise_per_min, max_spend_paise,"
                        + " max_runtime_seconds, idempotency_key, request_hash, state_changed_at, version, created_at,"
                        + " started_at, params, presets) values (?, ?, ?, 'batch', 'COMPLETED', 1, 'cuda-smoke-test',"
                        + " 'image@sha256:1', 1024, 20, 12, 1000, 600, ?, 'hash', ?, 0, ?, ?, '{}', '{}')",
                id,
                renter.id(),
                hostId,
                id.toString(),
                now,
                now,
                now);
        jdbc.update(
                "insert into sessions.attempts (session_id, attempt, host_id, gpu_uuids, command_id, minute_index_base,"
                        + " created_at, price_paise_per_min) values (?, 1, ?, ?, ?, 0, ?, 12)",
                id,
                hostId,
                new String[] {"GPU-evidence"},
                UUID.randomUUID(),
                now);
        return id;
    }

    /** Settles a session of {@code charged} minutes, {@code idle} of them with no GPU use, and looks at it. */
    private UUID settled(int charged, int idle, Received logs, Received outputs) {
        var id = session();
        when(minutes.of(id))
                .thenReturn(List.of(new ChargedMinutes.Attempt(1, charged, charged, idle, idle == charged ? 0 : 60)));
        when(traces.of(id, 1)).thenReturn(new SessionTraces.Trace(logs, NOTHING, outputs));
        var outcomes = mock(SessionOutcomes.class);
        when(outcomes.of(id)).thenReturn(realOutcomes.of(id));
        when(outcomes.hostOfAttempt(id, 1)).thenReturn(Optional.of(hostId));
        var evidence = new SessionEvidence(client, transactions, outcomes, traces, minutes, reviews, clock);
        evidence.on(new SessionSettled(id));
        evidence.on(new SessionSettled(id));
        evidence.look();
        evidence.look();
        return id;
    }

    private List<String> kinds(UUID session) {
        return jdbc.queryForList(
                "select s.kind from trust.abuse_signals s join trust.abuse_items i on i.id = s.item_id"
                        + " where i.session_id = ? order by s.kind",
                String.class,
                session);
    }

    private long postings() {
        return jdbc.queryForObject(
                "select count(*) from billing.ledger_entries where owner_id in (?, ?)",
                Long.class,
                renter.id(),
                hostId);
    }

    @Test
    void aJobThatLeftSomethingAndUsedTheGpuOpensNothing() throws Exception {
        var id = settled(30, 5, SOMETHING, NOTHING);

        assertThat(kinds(id)).isEmpty();
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        mvc.perform(admin.as(get("/admin/v1/sessions/" + id + "/evidence")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("collected"))
                .andExpect(jsonPath("$.attempts.length()").value(1))
                .andExpect(jsonPath("$.attempts[0].logs.files").value(3))
                .andExpect(jsonPath("$.attempts[0].logs.bytes").value(4096))
                .andExpect(jsonPath("$.attempts[0].logs.first").value(ARRIVED.toString()))
                .andExpect(jsonPath("$.attempts[0].outputs.files").value(0))
                .andExpect(jsonPath("$.attempts[0].chargedMinutes").value(30))
                .andExpect(jsonPath("$.attempts[0].idleMinutes").value(5))
                .andExpect(jsonPath("$.testJob").doesNotExist());
        mvc.perform(admin.as(get("/admin/v1/sessions/" + session() + "/evidence")))
                .andExpect(jsonPath("$.state").value("none"));
        mvc.perform(admin.as(get("/admin/v1/sessions/" + UUID.randomUUID() + "/evidence")))
                .andExpect(status().isNotFound());
    }

    @Test
    void tenChargedMinutesWithNothingToShowOpenAnItemAboutTheLaptopAndMoveNoMoney() {
        long postings = postings();
        var id = settled(10, 10, NOTHING, NOTHING);

        assertThat(kinds(id)).containsExactly("gpu_idle", "no_trace");
        assertThat(jdbc.queryForMap(
                        "select about, action, state, renter_id, host_id from trust.abuse_items where session_id = ?",
                        id))
                .containsEntry("about", "host")
                .containsEntry("action", "none")
                .containsEntry("state", "open")
                .containsEntry("host_id", hostId);
        assertThat(jdbc.queryForObject("select status from identity.users where id = ?", String.class, renter.id()))
                .isEqualTo("active");
        assertThat(jdbc.queryForList("select 1 from hosts.host_checks where host_id = ?", hostId))
                .as("nothing stops the laptop")
                .isEmpty();
        assertThat(jdbc.queryForList("select 1 from billing.host_payout_holds where host_id = ?", hostId))
                .isEmpty();

        var item = jdbc.queryForObject("select id from trust.abuse_items where session_id = ?", UUID.class, id);
        assertThat(reviews.clear(item, "It slept, and said so", AuditTrail.Actor.system("a test's admin")))
                .isInstanceOf(AbuseReviews.Result.Done.class);
        assertThat(jdbc.queryForObject("select refund_txn from trust.abuse_items where id = ?", UUID.class, item))
                .isNull();
        assertThat(postings()).isEqualTo(postings);
    }

    @Test
    void nineMinutesAreTooFewToSayAnything() {
        assertThat(kinds(settled(9, 9, NOTHING, NOTHING))).isEmpty();
    }
}
