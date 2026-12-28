package com.idleo.controlplane.trust.internal;

import com.idleo.controlplane.AccountLinks;
import com.idleo.controlplane.hosts.HostOwners;
import com.idleo.controlplane.sessions.SessionEnded;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * Two accounts renting from each other to look busy, well rated or paid (ADR 0087): nobody rents their own laptop, so someone
 * who would uses a second account. When a session ends, the pair behind it goes to the abuse queue, once, if
 *
 * <ul>
 *   <li>they share a payout detail or a device ({@link AccountLinks}), or
 *   <li>they rent mostly to each other: {@link #SESSIONS} sessions or more in 30 days, {@link #MOSTLY_PERCENT}% or more of what
 *       the renter rented and of what the owner's laptops ran.
 * </ul>
 *
 * <p>An admin reads it and decides; nothing here stops a session, holds money or suspends anyone. A pair already raised isn't
 * raised again for {@link #QUIET}.
 */
@Component
class PairedRentals {

    static final int SESSIONS = 5;
    static final int MOSTLY_PERCENT = 80;
    private static final Duration WINDOW = Duration.ofDays(30);
    private static final Duration QUIET = Duration.ofDays(90);
    private static final Set<String> SHARED = Set.of("same_device", "same_pan", "same_upi");

    private final JdbcClient jdbc;
    private final HostOwners owners;
    private final List<AccountLinks> links;
    private final AbuseReviews reviews;
    private final TestJobSettings tests;
    private final Clock clock;

    PairedRentals(
            JdbcClient jdbc,
            HostOwners owners,
            List<AccountLinks> links,
            AbuseReviews reviews,
            TestJobSettings tests,
            Clock clock) {
        this.tests = tests;
        this.jdbc = jdbc;
        this.owners = owners;
        this.links = links;
        this.reviews = reviews;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(SessionEnded event) {
        if (event.hostId() == null) {
            return;
        }
        var owner = owners.ownerOf(event.hostId()).orElse(null);
        // Our own test machine is rented by the one account it's for, and our test jobs go to every laptop (ADR 0093).
        if (owner == null
                || owner.equals(event.renterId())
                || tests.account().filter(event.renterId()::equals).isPresent()) {
            return;
        }
        var now = Instant.now(clock);
        var shared = links.stream()
                .flatMap(source -> source.linkedTo(event.renterId()).stream())
                .filter(link -> link.otherUser().equals(owner) && SHARED.contains(link.signal()))
                .map(AccountLinks.AccountLink::signal)
                .collect(Collectors.toCollection(java.util.TreeSet::new));
        if (!shared.isEmpty()) {
            raise(
                    event,
                    owner,
                    "linked_accounts",
                    "The renter and the laptop's owner share: " + String.join(", ", shared),
                    now);
            return;
        }
        var theirs =
                owners.ownedBy(owner).stream().map(HostOwners.OwnedHost::id).toList();
        var counts = jdbc.sql("""
                        select count(*) filter (where renter_id = :renter and host_id in (:hosts)) as together,
                               count(*) filter (where renter_id = :renter) as rented,
                               count(*) filter (where host_id in (:hosts)) as ran
                        from trust.ended_sessions
                        where ended_at >= :since and session_id <> :this
                          and (renter_id = :renter or host_id in (:hosts)) and host_id is not null
                        """)
                .param("renter", event.renterId())
                .param("hosts", theirs)
                .param("since", Timestamp.from(now.minus(WINDOW)))
                .param("this", event.sessionId())
                // This one ended just now: its own row may not be written yet, so it's counted here.
                .query((rs, n) -> new long[] {rs.getLong(1) + 1, rs.getLong(2) + 1, rs.getLong(3) + 1})
                .single();
        if (counts[0] >= SESSIONS
                && counts[0] * 100 >= counts[1] * MOSTLY_PERCENT
                && counts[0] * 100 >= counts[2] * MOSTLY_PERCENT) {
            raise(
                    event,
                    owner,
                    "rents_one_host",
                    "In 30 days, %d of the renter's %d sessions ran on this owner's laptops, which ran %d in all"
                            .formatted(counts[0], counts[1], counts[2]),
                    now);
        }
    }

    private void raise(SessionEnded event, UUID owner, String kind, String detail, Instant now) {
        int first = jdbc.sql("""
                        insert into trust.paired_rentals (renter_id, owner_id, raised_at)
                        values (:renter, :owner, :now)
                        on conflict (renter_id, owner_id) do update set raised_at = excluded.raised_at
                        where trust.paired_rentals.raised_at < :quiet
                        """)
                .param("renter", event.renterId())
                .param("owner", owner)
                .param("now", Timestamp.from(now))
                .param("quiet", Timestamp.from(now.minus(QUIET)))
                .update();
        if (first == 1) {
            reviews.raisePair(event.sessionId(), event.renterId(), event.hostId(), kind, detail);
        }
    }
}
