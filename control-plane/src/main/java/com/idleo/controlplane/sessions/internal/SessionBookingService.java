package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.images.CheckedImages;
import com.idleo.controlplane.sessions.GpuClasses;
import com.idleo.controlplane.sessions.RenterTerms;
import com.idleo.controlplane.sessions.SessionBookings;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The scheduler's view of sessions (ADR 0015): every change a state machine transition. */
@Service
class SessionBookingService implements SessionBookings {

    /**
     * A first attempt still REQUESTED this long after it was requested has missed its match: presence couldn't be read
     * through all of SessionMatcher's quick retries (1, 2, 4 and 8 s), or the match never ran. The re-match loop
     * takes it from there.
     */
    static final Duration STRANDED_AFTER = Duration.ofSeconds(20);

    private final SessionStore store;
    private final SessionJobs jobs;
    private final Checkpoints checkpoints;
    private final SessionStarts starts;
    private final SessionHolds holds;
    private final JdbcClient jdbc;
    private final ExchangeRates rates;

    SessionBookingService(
            SessionStore store,
            SessionJobs jobs,
            Checkpoints checkpoints,
            SessionStarts starts,
            SessionHolds holds,
            JdbcClient jdbc,
            ExchangeRates rates) {
        this.rates = rates;
        this.store = store;
        this.jobs = jobs;
        this.checkpoints = checkpoints;
        this.starts = starts;
        this.holds = holds;
        this.jdbc = jdbc;
    }

    @Override
    public boolean hasRun(UUID sessionId) {
        return holds.hasRun(sessionId);
    }

    @Override
    public Optional<BookingRequest> bookingRequest(UUID sessionId) {
        return store.find(sessionId)
                .flatMap(session -> jobs.spec(session)
                        .map(spec -> new BookingRequest(
                                session.id(),
                                session.renterId(),
                                session.state().name(),
                                session.version(),
                                session.attempt(),
                                spec,
                                vramNeededMb(session),
                                diskNeededMb(session),
                                session.maxPrice(),
                                session.maxSpend(),
                                terms(session),
                                jobs.image(session)
                                        .map(CheckedImages.Image::cudaNeeded)
                                        // A job that moves needs a driver for the CUDA it was built for (ADR 0095).
                                        .orElseGet(() -> session.attempt() == 1
                                                ? null
                                                : checkpoints.held(session.id()).cudaVersion()),
                                !session.secrets().isEmpty(),
                                memoryNeededMb(session),
                                jobs.uploads(session).stream()
                                        .anyMatch(named -> named.upload().inPieces()))));
    }

    /**
     * The least memory a laptop must lend the session: its template's least; on a move, what its first laptop gave it, so
     * it isn't killed for having less on the next (an attempt from before that was kept had its template's most).
     */
    private int memoryNeededMb(SessionStore.Session session) {
        var template = jobs.template(session).orElseThrow();
        if (session.attempt() == 1) {
            return template.minMemoryMb();
        }
        return jdbc.sql("""
                        select coalesce(memory_mb, :most) from sessions.attempts
                        where session_id = :id order by attempt limit 1
                        """)
                .param("most", template.memoryMb())
                .param("id", session.id())
                .query(Integer.class)
                .optional()
                .orElse(template.minMemoryMb());
    }

    /** As the booking locked them, whatever rates do meanwhile: a session matched again converts as it first did. */
    private RenterTerms terms(SessionStore.Session session) {
        var currency = session.maxSpend().currency();
        var quote = session.quoteId() == null
                ? new ExchangeRates.Quote(null, currency, 0, null, null, java.util.Map.of())
                : rates.quote(session.quoteId()).orElseThrow();
        return new RenterTerms(quote, session.hostsIn(), session.renterCountry());
    }

    /**
     * What the laptop's GPU must have: what was asked; on a move, at least the class of the card it picked, and the
     * class that holds the most its job said it used (ADR 0095).
     */
    private int vramNeededMb(SessionStore.Session session) {
        if (session.attempt() == 1) {
            return session.vramNeededMb();
        }
        var picked = session.choice().vramMb();
        int needed =
                picked == null ? session.vramNeededMb() : Math.max(session.vramNeededMb(), GpuClasses.classOf(picked));
        int used = checkpoints.held(session.id()).memoryUsedMb();
        return used > needed ? GpuClasses.roundUp(used) : needed;
    }

    @Override
    public boolean picked(UUID sessionId) {
        return store.find(sessionId)
                .filter(session -> session.choice().hostId() != null)
                .isPresent();
    }

    private int diskNeededMb(SessionStore.Session session) {
        var template = jobs.template(session).orElseThrow();
        // A job that moves brings its checkpoint with it.
        long checkpoint =
                session.attempt() == 1 ? 0 : checkpoints.held(session.id()).sizeBytes();
        return SessionDisk.neededMb(
                template,
                jobs.uploads(session).stream()
                                .mapToLong(named -> named.upload().sizeBytes())
                                .sum()
                        + jobs.imageBytes(session)
                        + checkpoint);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean match(
            UUID sessionId, int expectedVersion, UUID hostId, HourlyPrice price, HourlyPrice hostPrice, int memoryMb) {
        return store.transition(
                        sessionId,
                        SessionEvent.MATCH,
                        "matched",
                        expectedVersion,
                        new SessionStore.HostChange.Assign(hostId, price, hostPrice, memoryMb))
                == SessionStore.Outcome.APPLIED;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void hostFreeAtBooking(UUID sessionId) {
        store.hostFreeAtBooking(sessionId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean offerAccepted(UUID sessionId, String gpuUuid) {
        if (store.transition(sessionId, SessionEvent.OFFER_ACCEPTED, "offer_accepted", null, SessionStore.KEEP)
                != SessionStore.Outcome.APPLIED) {
            return false;
        }
        starts.queue(store.find(sessionId).orElseThrow(), gpuUuid);
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean offerDeclined(UUID sessionId, String reason) {
        return store.transition(sessionId, SessionEvent.OFFER_DECLINED, reason, null, SessionStore.CLEAR)
                == SessionStore.Outcome.APPLIED;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean noHostFree(UUID sessionId, String reason) {
        var state = store.find(sessionId).map(SessionStore.Session::state).orElse(null);
        var event = state == SessionState.MATCHED ? SessionEvent.OFFERS_EXHAUSTED : SessionEvent.NO_CANDIDATE;
        return store.transition(sessionId, event, reason, null, SessionStore.KEEP) == SessionStore.Outcome.APPLIED;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean cancel(UUID sessionId, String reason) {
        return store.transition(sessionId, SessionEvent.CANCEL, reason, null, SessionStore.KEEP)
                == SessionStore.Outcome.APPLIED;
    }

    @Override
    public List<AwaitingRematch> awaitingRematch() {
        return jdbc.sql("""
                        select id, attempt, state_changed_at from sessions.sessions
                        where state = 'REQUESTED' and (attempt > 1 or state_changed_at < :stranded)
                        order by state_changed_at
                        limit 100
                        """)
                .param("stranded", Timestamp.from(store.now().minus(STRANDED_AFTER)))
                // A stranded first attempt has waited for the loop since it was stranded, not since it was requested.
                .query((rs, n) -> new AwaitingRematch(
                        rs.getObject("id", UUID.class),
                        rs.getInt("attempt") > 1
                                ? rs.getTimestamp("state_changed_at").toInstant()
                                : rs.getTimestamp("state_changed_at")
                                        .toInstant()
                                        .plus(STRANDED_AFTER)))
                .list();
    }

    @Override
    public Set<UUID> hostsWithLiveSessions(Collection<UUID> hostIds) {
        if (hostIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(
                jdbc.sql("""
                        select host_id from sessions.sessions
                        where host_id in (:hostIds) and state in ('MATCHED', 'PROVISIONING', 'RUNNING', 'FINISHING')
                        """).param("hostIds", hostIds).query(UUID.class).list());
    }

    @Override
    public Set<UUID> hostsWithLiveSessions() {
        return new HashSet<>(jdbc.sql("""
                        select host_id from sessions.sessions
                        where state in ('MATCHED', 'PROVISIONING', 'RUNNING', 'FINISHING') and host_id is not null
                        """).query(UUID.class).list());
    }
}
