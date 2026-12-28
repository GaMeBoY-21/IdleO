package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.billing.PayoutHolds;
import com.idleo.controlplane.hosts.HostChecks;
import com.idleo.controlplane.hosts.HostPresence;
import com.idleo.controlplane.hosts.SchedulableHosts;
import com.idleo.controlplane.sessions.MeteredSessions;
import com.idleo.controlplane.sessions.PlatformJobs;
import com.idleo.controlplane.sessions.RenterTerms;
import com.idleo.controlplane.sessions.SessionOutcomes;
import com.idleo.controlplane.sessions.SessionTraces;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Small jobs of our own whose answer we can check (ADR 0093), booked as any renter books: "Run your code", through the same
 * booking, at the laptop's own price, from an account like any other. The laptop isn't told, then or later.
 *
 * <p><b>When:</b> on a new laptop once an admin has approved it, before any renter can use it; and on every open laptop at a
 * random time {@link #SOONEST} to {@link #LATEST} after its last one, about once a week. Never on a laptop its owner has paused or
 * keeps for themselves now: the booking refuses it as it refuses anyone. Never while a renter's session waits for a GPU, and a
 * weekly one that is running when a session starts to wait is stopped. {@code trust.test-jobs.daily-cap} is the most those of 24 hours
 * may cost together.
 *
 * <p><b>What it shows:</b> a wrong answer ({@link TestCalculation}), a program that failed, or one far slower than the GPU model it says it
 * is, opens a review, stops new jobs on the laptop and holds what it hasn't been paid, until an admin decides ({@link
 * AbuseReviews}). Anything else that ended the job early (the laptop went offline, its owner came back, we stopped it) shows
 * nothing, and it's tried again. A right answer says that something calculated it in time, on that day; it isn't proof of what every other
 * job got.
 *
 * <p>Nothing here changes a charge: the job costs its account what it would cost a renter.
 */
@Component
class TestJobs {

    static final Duration SOONEST = Duration.ofDays(4);
    static final Duration LATEST = Duration.ofDays(10);

    static final int SIZE = 4096;
    /** The work is what a GPU does in this long at {@link #USUAL_SHARE} of the most its model can do. */
    static final Duration WORK = Duration.ofSeconds(90);

    static final double USUAL_SHARE = 0.2;
    /** From its first second to its answer in storage. */
    static final Duration LIMIT = Duration.ofSeconds(180);

    static final Duration MAX_RUNTIME = Duration.ofMinutes(10);
    /** For a model we have no figure for: small enough for any card that may host, and its time isn't judged. */
    static final int UNKNOWN_GFLOPS = 2000;
    /** The minutes of the laptop's price a job may cost at most: its longest, and the lease that may outlast it. */
    static final int MOST_MINUTES = 12;

    private static final String ANSWER = "rows.txt";
    private static final int MOST_ANSWER_BYTES = 256 * 1024;
    /** What the folder is called: words a student's own might have. */
    private static final List<String> FOLDERS = List.of(
            "matmul", "gpu-notes", "linear-algebra", "week-3", "torch-practice", "experiments", "bench", "project");

    /** How a job ends when its own program is why (jobcore's codes); any other end says nothing of the GPU. */
    private static final Set<String> PROGRAM_FAILED = Set.of("job_failed", "out_of_memory");

    private static final Set<String> OVER =
            Set.of("COMPLETED", "FAILED", "NO_HOST_FREE", "ENDED_REFUNDED", "CANCELLED");

    private static final Logger log = LoggerFactory.getLogger(TestJobs.class);

    private record Job(
            UUID id,
            UUID hostId,
            boolean beforeOpening,
            TestCalculation calculation,
            Duration limit,
            long maxSpend,
            @Nullable UUID sessionId) {}

    /** What a test's session came to. */
    private record Verdict(
            String state,
            @Nullable String kind,
            @Nullable String detail,
            @Nullable Integer seconds,
            int attempt) {

        static Verdict nothing(String why) {
            return new Verdict("no_answer", null, why, null, 0);
        }
    }

    private final TestJobSettings settings;
    private final PlatformJobs jobs;
    private final SchedulableHosts hosts;
    private final HostChecks checks;
    private final HostPresence presence;
    private final SessionOutcomes outcomes;
    private final MeteredSessions sessions;
    private final SessionTraces traces;
    private final AbuseReviews reviews;
    private final PayoutHolds holds;
    private final AccountProfiles profiles;
    private final ExchangeRates rates;
    private final OneAtATime oneAtATime;
    private final EvidenceMetrics metrics;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    TestJobs(
            TestJobSettings settings,
            PlatformJobs jobs,
            SchedulableHosts hosts,
            HostChecks checks,
            HostPresence presence,
            SessionOutcomes outcomes,
            MeteredSessions sessions,
            SessionTraces traces,
            AbuseReviews reviews,
            PayoutHolds holds,
            AccountProfiles profiles,
            ExchangeRates rates,
            OneAtATime oneAtATime,
            EvidenceMetrics metrics,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            IdGenerator ids,
            Clock clock) {
        this.settings = settings;
        this.jobs = jobs;
        this.hosts = hosts;
        this.checks = checks;
        this.presence = presence;
        this.outcomes = outcomes;
        this.sessions = sessions;
        this.traces = traces;
        this.reviews = reviews;
        this.holds = holds;
        this.profiles = profiles;
        this.rates = rates;
        this.oneAtATime = oneAtATime;
        this.metrics = metrics;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.ids = ids;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${trust.test-jobs.every}", initialDelayString = "${trust.test-jobs.every}")
    void tick() {
        oneAtATime.run("test-jobs", this::turn);
    }

    void turn() {
        for (var job : inState("booked")) {
            each(job, this::judge);
        }
        var waiting = checks.checking();
        metrics.waiting(waiting.values().stream().min(Comparator.naturalOrder()).orElse(null));
        var account = settings.account().orElse(null);
        if (account == null) {
            return;
        }
        // One planned just before this instance, or another, stopped: its key is the job's id, so it's booked once.
        for (var job : inState("planned")) {
            each(job, planned -> book(account, planned));
        }
        boolean rentersWait = jobs.rentersWait(account);
        if (rentersWait) {
            for (var job : inState("booked")) {
                if (!job.beforeOpening()) {
                    each(job, weekly -> jobs.stop(account, java.util.Objects.requireNonNull(weekly.sessionId())));
                }
            }
        }
        next(account, waiting.keySet(), rentersWait).ifPresent(job -> each(job, planned -> book(account, planned)));
    }

    /** One job's trouble (storage that doesn't answer, say) keeps no other waiting; it's gone over again next time. */
    private static void each(Job job, java.util.function.Consumer<Job> step) {
        try {
            step.accept(job);
        } catch (RuntimeException e) {
            log.warn("Test job {} couldn't be taken further now", job.id(), e);
        }
    }

    // ---- Which laptop, and what it's given ----

    /** Plans one job for the laptop most due, a new one first; empty when none is due, or the day's money is spent. */
    private Optional<Job> next(UUID account, Set<UUID> checking, boolean onlyNew) {
        var now = Instant.now(clock);
        var open = hosts.listedForBatch().stream()
                .filter(host -> !host.paused() && host.openTo(account))
                .filter(host -> host.testRenterId() == null || checking.contains(host.hostId()))
                .toList();
        var ids = open.stream().map(SchedulableHosts.Candidate::hostId).toList();
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        var turns = turns(ids, checking, now);
        var online = presence.online(ids);
        var due = open.stream()
                .filter(host -> online.contains(host.hostId()))
                .filter(host -> !onlyNew || checking.contains(host.hostId()))
                .filter(host -> !turns.get(host.hostId()).isAfter(now))
                .min(Comparator.comparing((SchedulableHosts.Candidate host) -> !checking.contains(host.hostId()))
                        .thenComparing(host -> turns.get(host.hostId())));
        return due.flatMap(host -> plan(account, host, checking.contains(host.hostId()), now));
    }

    /** When each laptop's next job is due; one seen for the first time is given a random time in its first week. */
    private Map<UUID, Instant> turns(List<UUID> hostIds, Set<UUID> checking, Instant now) {
        for (var hostId : hostIds) {
            jdbc.sql("""
                            insert into trust.test_turns (host_id, next_at) values (:host, :next)
                            on conflict (host_id) do nothing
                            """)
                    .param("host", hostId)
                    .param(
                            "next",
                            Timestamp.from(
                                    checking.contains(hostId) ? now : between(now, Duration.ZERO, Duration.ofDays(7))))
                    .update();
        }
        var turns = new java.util.HashMap<UUID, Instant>();
        jdbc.sql("select host_id, next_at from trust.test_turns where host_id in (:hosts)")
                .param("hosts", hostIds)
                .query((rs, n) -> turns.put(
                        rs.getObject("host_id", UUID.class),
                        rs.getTimestamp("next_at").toInstant()))
                .list();
        return turns;
    }

    private Optional<Job> plan(UUID account, SchedulableHosts.Candidate host, boolean beforeOpening, Instant now) {
        var price = price(account, host);
        long maxSpend = price.forMinutes(MOST_MINUTES).minorUnits();
        // What each may cost counts whole, so the day's jobs can't cost more than the cap whatever they come to.
        long today = jdbc.sql("""
                        select coalesce(sum(max_spend), 0) from trust.test_jobs where created_at > :since and currency = :currency
                        """)
                .param("since", Timestamp.from(now.minus(Duration.ofDays(1))))
                .param("currency", price.currency().getCurrencyCode())
                .query(Long.class)
                .single();
        if (today + maxSpend > settings.dailyCap()) {
            return Optional.empty();
        }
        var most = checks.mostGflops(host.gpuModel());
        var calculation =
                TestCalculation.of(random, SIZE, most.orElse(UNKNOWN_GFLOPS) * USUAL_SHARE * WORK.toSeconds());
        var job = new Job(
                ids.newId(),
                host.hostId(),
                beforeOpening,
                calculation,
                most.isPresent() ? LIMIT : MAX_RUNTIME,
                maxSpend,
                null);
        int planned = jdbc.sql("""
                        insert into trust.test_jobs (id, host_id, before_opening, seed, size, blocks, threshold,
                                                     limit_seconds, max_spend, currency, state, created_at)
                        values (:id, :host, :before, :seed, :size, :blocks, :threshold, :limit, :maxSpend, :currency,
                                'planned', :now)
                        on conflict do nothing
                        """)
                .param("id", job.id())
                .param("host", job.hostId())
                .param("before", beforeOpening)
                .param("seed", calculation.seed())
                .param("size", calculation.size())
                .param("blocks", calculation.blocks())
                .param("threshold", calculation.threshold())
                .param("limit", job.limit().toSeconds())
                .param("maxSpend", maxSpend)
                .param("currency", price.currency().getCurrencyCode())
                .param("now", Timestamp.from(now))
                .update();
        return planned == 1 ? Optional.of(job) : Optional.empty();
    }

    private HourlyPrice price(UUID account, SchedulableHosts.Candidate host) {
        return RenterTerms.browsing(profiles.of(account), rates).priceOf(host.price());
    }

    /** Books a planned job; one the booking refuses (the laptop is busy, or its owner is) is dropped, for another time. */
    private void book(UUID account, Job job) {
        var host = hosts.listedForBatch(List.of(job.hostId())).stream().findFirst();
        if (host.isEmpty()) {
            drop(job, "not offered any more");
            return;
        }
        UUID session;
        try {
            session = jobs.book(
                    account,
                    new PlatformJobs.Job(
                            job.id(),
                            FOLDERS.get(Math.floorMod(job.calculation().seed(), FOLDERS.size())),
                            job.calculation().code(),
                            host.get().listingId(),
                            price(account, host.get()).perHour().minorUnits(),
                            MAX_RUNTIME,
                            job.maxSpend()));
        } catch (ApiProblem refused) {
            drop(job, refused.getMessage());
            return;
        }
        jdbc.sql(
                        "update trust.test_jobs set state = 'booked', session_id = :session where id = :id and state = 'planned'")
                .param("session", session)
                .param("id", job.id())
                .update();
    }

    private void drop(Job job, @Nullable String why) {
        metrics.testJob("refused");
        transactions.executeWithoutResult(status -> {
            jdbc.sql("delete from trust.test_jobs where id = :id and state = 'planned'")
                    .param("id", job.id())
                    .update();
            again(
                    job.hostId(),
                    job.beforeOpening()
                            ? Instant.now(clock).plus(Duration.ofMinutes(10))
                            : between(Instant.now(clock), Duration.ofMinutes(20), Duration.ofMinutes(60)),
                    why);
        });
    }

    private void again(UUID hostId, Instant next, @Nullable String refusal) {
        jdbc.sql("update trust.test_turns set next_at = :next, refusal = :refusal where host_id = :host")
                .param("next", Timestamp.from(next))
                .param("refusal", refusal == null ? null : refusal.substring(0, Math.min(500, refusal.length())))
                .param("host", hostId)
                .update();
    }

    private Instant between(Instant now, Duration soonest, Duration latest) {
        return now.plusSeconds(random.nextLong(soonest.toSeconds(), latest.toSeconds() + 1));
    }

    // ---- What it came to ----

    private void judge(Job job) {
        var sessionId = java.util.Objects.requireNonNull(job.sessionId());
        var outcome = outcomes.of(sessionId);
        if (outcome.isPresent() && !OVER.contains(outcome.get().state())) {
            return;
        }
        // Outside the transaction: it reads storage and calculates for about a second.
        var verdict = outcome.map(known -> verdict(job, known)).orElseGet(() -> Verdict.nothing("the session is gone"));
        transactions.executeWithoutResult(status -> settle(job, sessionId, verdict));
    }

    private Verdict verdict(Job job, SessionOutcomes.Outcome outcome) {
        if (outcome.stoppedFor() != null) {
            return Verdict.nothing(outcome.stoppedFor());
        }
        var attempt = sessions.attempts(outcome.sessionId()).stream()
                .filter(one -> one.runningAt() != null)
                .reduce((first, second) -> second)
                .orElse(null);
        if (attempt == null) {
            return Verdict.nothing(String.valueOf(outcome.endCode()));
        }
        int number = attempt.attempt();
        if (!outcome.state().equals("COMPLETED")) {
            var code = String.valueOf(outcome.endCode());
            if (code.equals("timed_out")) {
                return new Verdict(
                        "failed",
                        "test_slow",
                        "No answer in " + MAX_RUNTIME.toMinutes() + " minutes, the longest it may run",
                        null,
                        number);
            }
            return PROGRAM_FAILED.contains(code) || code.startsWith("exit_code_")
                    ? new Verdict("failed", "test_wrong", "The program ended with " + code, null, number)
                    : Verdict.nothing(code);
        }
        var answer = traces.output(outcome.sessionId(), number, ANSWER, MOST_ANSWER_BYTES);
        if (answer.isEmpty()) {
            return new Verdict("failed", "test_wrong", "It ended well, but no answer reached storage", null, number);
        }
        int seconds = (int)
                Duration.between(attempt.runningAt(), answer.get().arrivedAt()).toSeconds();
        var wrong = job.calculation().wrong(new String(answer.get().content(), StandardCharsets.UTF_8), random);
        if (wrong.isPresent()) {
            return new Verdict("failed", "test_wrong", "Its answer is wrong: " + wrong.get(), seconds, number);
        }
        return seconds > job.limit().toSeconds()
                ? new Verdict(
                        "failed",
                        "test_slow",
                        "The right answer took " + seconds + " seconds; a GPU of this model needs under "
                                + job.limit().toSeconds(),
                        seconds,
                        number)
                : new Verdict("passed", null, null, seconds, number);
    }

    private void settle(Job job, UUID sessionId, Verdict verdict) {
        var now = Instant.now(clock);
        int settled = jdbc.sql("""
                        update trust.test_jobs set state = :state, ended_at = :now, seconds = :seconds, detail = :detail
                        where id = :id and state = 'booked'
                        """)
                .param("state", verdict.state())
                .param("now", Timestamp.from(now))
                .param("seconds", verdict.seconds())
                .param("detail", verdict.detail())
                .param("id", job.id())
                .update();
        if (settled == 0) {
            return;
        }
        metrics.testJob(verdict.state());
        switch (verdict.state()) {
            case "passed" -> {
                checks.passed(job.hostId());
                again(job.hostId(), between(now, SOONEST, LATEST), null);
            }
            case "failed" -> {
                var renter = outcomes.of(sessionId).orElseThrow().renterId();
                var review = reviews.raiseAboutLaptop(
                        sessionId,
                        verdict.attempt(),
                        renter,
                        job.hostId(),
                        java.util.Objects.requireNonNull(verdict.kind()),
                        java.util.Objects.requireNonNull(verdict.detail()));
                checks.stop(job.hostId());
                holds.holdHost(review, job.hostId());
                // Asked again soon after an admin lets it go on; it isn't offered to anyone until then.
                again(job.hostId(), between(now, Duration.ofHours(1), Duration.ofDays(1)), null);
            }
            default ->
                again(
                        job.hostId(),
                        job.beforeOpening()
                                ? now.plus(Duration.ofMinutes(10))
                                : between(now, Duration.ofHours(1), Duration.ofHours(6)),
                        verdict.detail());
        }
    }

    private List<Job> inState(String state) {
        return jdbc.sql("select * from trust.test_jobs where state = :state order by created_at")
                .param("state", state)
                .query(TestJobs::job)
                .list();
    }

    private static Job job(ResultSet rs, int row) throws SQLException {
        return new Job(
                rs.getObject("id", UUID.class),
                rs.getObject("host_id", UUID.class),
                rs.getBoolean("before_opening"),
                new TestCalculation(
                        rs.getLong("seed"), rs.getInt("size"), rs.getInt("blocks"), rs.getLong("threshold")),
                Duration.ofSeconds(rs.getInt("limit_seconds")),
                rs.getLong("max_spend"),
                rs.getObject("session_id", UUID.class));
    }
}
