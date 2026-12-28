package com.idleo.controlplane.trust.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.TestHosts;
import com.idleo.controlplane.TestHosts.ConnectedHost;
import com.idleo.controlplane.TestUsers;
import com.idleo.controlplane.TestUsers.TestUser;
import com.idleo.controlplane.billing.PayoutHolds;
import com.idleo.controlplane.billing.internal.TestCredit;
import com.idleo.controlplane.hosts.HostChecks;
import com.idleo.controlplane.hosts.HostPresence;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.sessions.MeteredSessions;
import com.idleo.controlplane.sessions.PlatformJobs;
import com.idleo.controlplane.sessions.SessionOutcomes;
import com.idleo.controlplane.sessions.SessionTraces;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.grpc.test.autoconfigure.LocalGrpcServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Our own jobs with a known answer (ADR 0093): booked as a renter books, on a real laptop's stream; a new laptop opens to renters
 * only once it has given the right answer, and one that gives a wrong or a far too slow one gets no more jobs and no payout until an
 * admin decides. What the laptop did is made up here; that a real GPU gives the right answer in time is for a real laptop.
 */
@ControlPlaneTest
class TestJobsTests {

    private static final long CAP = 100_000;
    private static final Instant RAN_FROM = Instant.parse("2026-12-28T09:00:00Z");

    @Autowired
    MockMvc mvc;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    PlatformJobs jobs;

    @Autowired
    AbuseReviews reviews;

    @Autowired
    HostChecks checks;

    @LocalGrpcServerPort
    int grpcPort;

    private final SessionOutcomes outcomes = mock(SessionOutcomes.class);
    private final MeteredSessions sessions = mock(MeteredSessions.class);
    private final SessionTraces traces = mock(SessionTraces.class);

    private TestUser account;
    private ConnectedHost host;

    @BeforeEach
    void setUp() throws Exception {
        account = TestUsers.signUpLasting(mvc, Duration.ofDays(1));
        TestCredit.grant(context, account.id(), CAP);
        host = TestHosts.ready(mvc, grpcPort, jdbc, 2);
        when(outcomes.of(any())).thenReturn(Optional.empty());
    }

    @AfterEach
    void tearDown() {
        jdbc.queryForList("select id from sessions.sessions where renter_id = ?", UUID.class, account.id())
                .forEach(session -> jobs.stop(account.id(), session));
        host.disconnect();
        jdbc.update("delete from trust.test_jobs where host_id = ?", host.id());
        jdbc.update("delete from trust.test_turns where host_id = ?", host.id());
        jdbc.update("delete from hosts.host_checks where host_id = ?", host.id());
        jdbc.update("update billing.host_payout_holds set released_at = held_at where host_id = ?", host.id());
        clock.reset();
    }

    private TestJobs jobsWith(long cap) {
        return new TestJobs(
                new TestJobSettings(new TestJobSettings.Properties(account.id(), cap, Duration.ofMinutes(1)), jobs),
                jobs,
                context.getBean(SchedulableHosts.class),
                checks,
                context.getBean(HostPresence.class),
                outcomes,
                sessions,
                traces,
                reviews,
                context.getBean(PayoutHolds.class),
                context.getBean(AccountProfiles.class),
                context.getBean(ExchangeRates.class),
                context.getBean(OneAtATime.class),
                context.getBean(EvidenceMetrics.class),
                context.getBean(JdbcClient.class),
                context.getBean(PlatformTransactionManager.class),
                context.getBean(IdGenerator.class),
                clock);
    }

    /** As an approval leaves a new laptop while test jobs are on ({@code HostActivationTests}). */
    private void approved() {
        jdbc.update("update hosts.hosts set status = 'pending' where id = ?", host.id());
        jdbc.update(
                "insert into hosts.host_checks (host_id, state, renter_id, since) values (?, 'checking', ?, ?)",
                host.id(),
                account.id(),
                Timestamp.from(clock.instant()));
    }

    private void due() {
        jdbc.update(
                "insert into trust.test_turns (host_id, next_at) values (?, ?)"
                        + " on conflict (host_id) do update set next_at = excluded.next_at",
                host.id(),
                Timestamp.from(clock.instant().minusSeconds(1)));
    }

    private Map<String, Object> job() {
        return jdbc.queryForMap("select * from trust.test_jobs where host_id = ?", host.id());
    }

    private List<String> states() {
        return jdbc.queryForList("select state from trust.test_jobs where host_id = ?", String.class, host.id());
    }

    private String hostStatus() {
        return jdbc.queryForObject("select status from hosts.hosts where id = ?", String.class, host.id());
    }

    private List<String> check() {
        return jdbc.queryForList("select state from hosts.host_checks where host_id = ?", String.class, host.id());
    }

    private boolean held() {
        return jdbc.queryForObject(
                "select exists (select 1 from billing.host_payout_holds where host_id = ? and released_at is null)",
                Boolean.class,
                host.id());
    }

    private UUID listing() {
        return jdbc.queryForObject("select listing_id from hosts.hosts where id = ?", UUID.class, host.id());
    }

    private int rent(TestUser renter) throws Exception {
        return mvc.perform(post("/v1/sessions")
                        .header("Authorization", renter.bearer())
                        .header("Idempotency-Key", "\"" + UUID.randomUUID() + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"templateId": "cuda-smoke-test", "maxSpendPaise": 10000, "gpu": "%s",
                                 "gpuPricePerHour": 120, "ifLost": "stop"}
                                """.formatted(listing())))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    /** Makes the booked job one small enough to work out here, and has it end as {@code state} for {@code code}. */
    private TestCalculation ended(String state, String code) {
        var small = new TestCalculation(7, 64, 32, TestCalculation.threshold(64, 32));
        jdbc.update(
                "update trust.test_jobs set seed = ?, size = ?, blocks = ?, threshold = ? where host_id = ?",
                small.seed(),
                small.size(),
                small.blocks(),
                small.threshold(),
                host.id());
        var session = (UUID) job().get("session_id");
        when(outcomes.of(session))
                .thenReturn(Optional.of(new SessionOutcomes.Outcome(
                        session, account.id(), "Run your code", state, code, null, RAN_FROM)));
        when(outcomes.hostOfAttempt(session, 1)).thenReturn(Optional.of(host.id()));
        var price = HourlyPrice.ofPaisePerMinute(2);
        when(sessions.attempts(session))
                .thenReturn(List.of(new MeteredSessions.Attempt(
                        1, host.id(), price, price, null, 0, RAN_FROM, RAN_FROM, RAN_FROM.plusSeconds(120))));
        return small;
    }

    private void answered(String answer, int seconds) {
        when(traces.output(any(), eq(1), eq("rows.txt"), anyInt()))
                .thenReturn(Optional.of(new SessionTraces.StoredOutput(
                        answer.getBytes(StandardCharsets.UTF_8), RAN_FROM.plusSeconds(seconds))));
    }

    @Test
    void aNewLaptopIsOpenedToRentersOnlyByTheRightAnswer() throws Exception {
        approved();
        var renter = TestUsers.signUp(mvc);
        TestCredit.grant(context, renter.id(), 50_000);
        var tests = jobsWith(CAP);
        assertThat(rent(renter)).as("nobody else rents it meanwhile").isEqualTo(404);

        tests.turn();

        var booked = job();
        assertThat(booked).containsEntry("state", "booked").containsEntry("before_opening", true);
        var session = jdbc.queryForMap("select * from sessions.sessions where id = ?", booked.get("session_id"));
        assertThat(session)
                .containsEntry("renter_id", account.id())
                .containsEntry("template_id", "run-code-simulated")
                .containsEntry("state", "MATCHED")
                .containsEntry("idempotency_key", booked.get("id").toString());
        assertThat(host.nextOffer(Duration.ofSeconds(10)))
                .as("offered as any job is")
                .isPresent();

        answered(ended("COMPLETED", null).answer(), 95);
        jobsWith(CAP).turn();

        assertThat(states()).containsExactly("passed");
        assertThat(job()).containsEntry("seconds", 95);
        assertThat(hostStatus()).isEqualTo("active");
        assertThat(check()).isEmpty();
        assertThat(held()).isFalse();
        assertThat(jdbc.queryForObject(
                                "select next_at from trust.test_turns where host_id = ?", Timestamp.class, host.id())
                        .toInstant())
                .isBetween(
                        clock.instant().plus(TestJobs.SOONEST).minusSeconds(60),
                        clock.instant().plus(TestJobs.LATEST));
    }

    @Test
    void aWrongAnswerStopsNewJobsAndHoldsItsEarningsUntilAnAdminClearsIt() throws Exception {
        due();
        jobsWith(CAP).turn();
        assertThat(job()).containsEntry("before_opening", false);
        ended("COMPLETED", null);
        answered("0 1\n0 2\n", 60);

        jobsWith(CAP).turn();

        assertThat(states()).containsExactly("failed");
        assertThat(check()).containsExactly("stopped");
        assertThat(held()).isTrue();
        assertThat(hostStatus()).as("nobody suspended it").isEqualTo("active");
        var item = jdbc.queryForObject(
                "select id from trust.abuse_items where session_id = ?", UUID.class, job().get("session_id"));
        assertThat(reviews.signals(item)).extracting(AbuseReviews.Signal::kind).containsExactly("test_wrong");
        assertThat(jdbc.queryForObject("select status from identity.users where id = ?", String.class, account.id()))
                .isEqualTo("active");
        jobs.stop(account.id(), (UUID) job().get("session_id"));
        var renter = TestUsers.signUp(mvc);
        TestCredit.grant(context, renter.id(), 50_000);
        assertThat(rent(renter)).as("no new job").isEqualTo(409);
        var owner = mvc.perform(get("/v1/hosts/" + host.id()).header("Authorization", host.agent().bearer))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(owner).as("its owner is told").contains("\"newJobsStopped\":true");

        var admin = AuditTrail.Actor.system("a test's admin");
        assertThat(reviews.confirm(item, true, "Not the renter's doing", admin))
                .isInstanceOf(AbuseReviews.Result.Refused.class);
        assertThat(reviews.clear(item, "Its driver was broken that day", admin))
                .isInstanceOf(AbuseReviews.Result.Done.class);

        assertThat(check()).isEmpty();
        assertThat(held()).isFalse();
        assertThat(rent(renter)).as("open again").isEqualTo(201);
        cancelAll(renter);
    }

    private void cancelAll(TestUser renter) {
        jdbc.queryForList("select id from sessions.sessions where renter_id = ?", UUID.class, renter.id())
                .forEach(session -> jobs.stop(renter.id(), session));
    }

    @Test
    void theRightAnswerFarTooSlowlyFailsToo() {
        due();
        jobsWith(CAP).turn();
        answered(ended("COMPLETED", null).answer(), (int) TestJobs.LIMIT.toSeconds() + 1);

        jobsWith(CAP).turn();

        // The tests' GPU is one we have a figure for, or this one's time wouldn't be judged.
        assertThat(checks.mostGflops("NVIDIA GeForce RTX 4060 Laptop GPU")).isPresent();
        assertThat(job()).containsEntry("limit_seconds", (int) TestJobs.LIMIT.toSeconds());
        assertThat(states()).containsExactly("failed");
        assertThat(check()).containsExactly("stopped");
    }

    @Test
    void aJobTheLaptopNeverFinishedShowsNothingAndIsTriedAgain() {
        approved();
        jobsWith(CAP).turn();
        ended("FAILED", "start_timeout");

        jobsWith(CAP).turn();

        assertThat(states()).containsExactly("no_answer");
        assertThat(check()).as("still waiting for one that ends").containsExactly("checking");
        assertThat(held()).isFalse();
        assertThat(jdbc.queryForObject(
                                "select next_at from trust.test_turns where host_id = ?", Timestamp.class, host.id())
                        .toInstant())
                .isBefore(clock.instant().plus(Duration.ofMinutes(11)));
    }

    @Test
    void theDaysMoneyIsNeverPassedAndNoneIsBookedWhileARenterWaits() {
        approved();
        jobsWith(23).turn();
        assertThat(states()).as("12 minutes at 2 paise is 24").isEmpty();
        jobsWith(0).turn();
        assertThat(states()).as("off").isEmpty();

        jdbc.update("delete from hosts.host_checks where host_id = ?", host.id());
        jdbc.update("update hosts.hosts set status = 'active' where id = ?", host.id());
        due();
        jobsWith(CAP).turn();
        var weekly = (UUID) job().get("session_id");
        ended("RUNNING", null);
        var waiting = mock(PlatformJobs.class);
        when(waiting.rentersWait(account.id())).thenReturn(true);
        when(waiting.offered()).thenReturn(true);
        var real = jobs;
        jobs = waiting;
        try {
            jobsWith(CAP).turn();
        } finally {
            jobs = real;
        }
        org.mockito.Mockito.verify(waiting).stop(account.id(), weekly);
        org.mockito.Mockito.verify(waiting, org.mockito.Mockito.never()).book(any(), any());
    }

    /** What the laptop is sent is a job like any other: nothing in its session, or its folder's name, says it's ours. */
    @Test
    void nothingTellsTheLaptopWhichJobItIs() {
        due();
        jobsWith(CAP).turn();

        var session = (UUID) job().get("session_id");
        var row = jdbc.queryForMap("select * from sessions.sessions where id = ?", session);
        var folder =
                jdbc.queryForObject("select name from sessions.uploads where user_id = ?", String.class, account.id());
        assertThat(row.toString() + folder)
                .doesNotContainIgnoringCase("test-job")
                .doesNotContainIgnoringCase("canary");
    }
}
