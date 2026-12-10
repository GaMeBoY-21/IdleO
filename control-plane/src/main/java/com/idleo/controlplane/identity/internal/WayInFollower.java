package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.identity.SecurityLog;
import com.idleo.controlplane.identity.WayInChanged;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The account follows the provider (ADR 0068): its verified email, its proven number and its ways in are what the
 * newest token says, never a request body. A token issued before the one they were last read from is ignored, so a
 * device still holding a token from before a change can't undo it (tokens count whole seconds, so one from the same second
 * is read).
 *
 * <p>Each way added, removed or changed goes in the security log and the person is told ({@link WayInChanged}). A removal
 * or change the person asked for here ({@link WayInPermits}) signs out every other device; one nobody asked for here
 * (straight at the provider) signs out every device. An email or token that's no longer verified never clears the
 * account's: only a different verified one replaces it.
 */
@Component
class WayInFollower {

    private static final Logger log = LoggerFactory.getLogger(WayInFollower.class);

    /** What the account last had. {@code email} only when verified. */
    record Known(
            @Nullable String email,
            @Nullable String phone,
            Set<WaysIn.Way> ways,
            @Nullable Instant seenAt) {}

    enum Kind {
        ADDED,
        REMOVED,
        CHANGED;

        String code() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    record Change(WaysIn.Way way, Kind kind) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final SecurityLog security;
    private final ApplicationEventPublisher events;
    private final WayInPermits permits;
    private final SignOuts signOuts;
    private final IdGenerator ids;
    private final Clock clock;

    WayInFollower(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            SecurityLog security,
            ApplicationEventPublisher events,
            WayInPermits permits,
            SignOuts signOuts,
            IdGenerator ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.security = security;
        this.events = events;
        this.permits = permits;
        this.signOuts = signOuts;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * What changed from {@code before} to what a newer token says. A different verified email or number is a change of
     * that way, not a removal and an addition.
     */
    static List<Change> changes(Known before, @Nullable String email, @Nullable String phone, Set<WaysIn.Way> after) {
        var changes = new ArrayList<Change>();
        var changed = EnumSet.noneOf(WaysIn.Way.class);
        if (before.email() != null && email != null && !before.email().equalsIgnoreCase(email)) {
            changed.add(WaysIn.Way.EMAIL);
        }
        if (before.phone() != null && phone != null && !before.phone().equals(phone)) {
            changed.add(WaysIn.Way.PHONE);
        }
        for (var way : WaysIn.Way.values()) {
            if (changed.contains(way)) {
                changes.add(new Change(way, Kind.CHANGED));
            } else if (after.contains(way) && !before.ways().contains(way)) {
                changes.add(new Change(way, Kind.ADDED));
            } else if (!after.contains(way) && before.ways().contains(way)) {
                changes.add(new Change(way, Kind.REMOVED));
            }
        }
        return changes;
    }

    /** A new account's number and ways in, from its first token, in the caller's transaction. */
    void first(UUID userId, SignInClaims claims) {
        jdbc.sql("""
                        update identity.users
                        set phone_number = :phone, ways_in = string_to_array(:ways, ','), ways_in_seen_at = :seen
                        where id = :id
                        """)
                .param("phone", claims.waysIn().contains(WaysIn.Way.PHONE) ? claims.phoneNumber() : null)
                .param("ways", String.join(",", WaysIn.codes(claims.waysIn())))
                .param("seen", claims.issuedAt() == null ? null : Timestamp.from(claims.issuedAt()))
                .param("id", userId)
                .update();
    }

    /** Takes what a newer token says, telling the person and signing out what must be. */
    void follow(UUID userId, Known known, SignInClaims claims) {
        var issued = claims.issuedAt();
        if (issued == null || (known.seenAt() != null && issued.isBefore(known.seenAt()))) {
            return;
        }
        var verified = claims.emailVerified()
                && claims.email() != null
                && !claims.email().isBlank();
        var email = verified ? claims.email() : known.email();
        var phone = claims.waysIn().contains(WaysIn.Way.PHONE) ? claims.phoneNumber() : null;
        var ways = EnumSet.noneOf(WaysIn.Way.class);
        ways.addAll(claims.waysIn());
        if (email != null && !verified && known.ways().contains(WaysIn.Way.EMAIL)) {
            // A token without the verified email (a phone token from before it was added) doesn't take the email away.
            ways.add(WaysIn.Way.EMAIL);
        }
        var sameEmail = Objects.equals(lower(email), lower(known.email()));
        if (sameEmail && Objects.equals(phone, known.phone()) && ways.equals(known.ways())) {
            return;
        }
        transactions.executeWithoutResult(status -> {
            if (phone != null && !phone.equals(known.phone()) && heldElsewhere(userId, phone)) {
                // Not possible in one provider project; across two issuers in a provider move it would be. Never taken.
                log.warn("A token gave account {} a number another account has; the number is left as it was", userId);
                return;
            }
            int updated = jdbc.sql("""
                            update identity.users
                            set email = :email, email_verified = (cast(:email as text) is not null), phone_number = :phone,
                                ways_in = string_to_array(:ways, ','), ways_in_seen_at = :seen,
                                updated_at = :now, version = version + 1
                            where id = :id and status <> 'erased'
                              and (ways_in_seen_at is null or ways_in_seen_at <= :seen)
                            """)
                    .param("email", email)
                    .param("phone", phone)
                    .param("ways", String.join(",", WaysIn.codes(ways)))
                    .param("seen", Timestamp.from(issued))
                    .param("now", Timestamp.from(Instant.now(clock)))
                    .param("id", userId)
                    .update();
            if (updated == 0) {
                return;
            }
            if (!Objects.equals(phone, known.phone())) {
                // A number support refused (ADR 0068) was removed or changed: the account's new number isn't refused.
                int cleared = jdbc.sql("""
                                update identity.users set number_check = null, number_check_since = null
                                where id = :id and number_check = 'refused'
                                """).param("id", userId).update();
                if (cleared == 1) {
                    security.record(SecurityLog.Kind.NUMBER_CHECK_CLEARED, userId, "number_changed");
                }
            }
            if (!sameEmail && known.email() != null) {
                security.record(SecurityLog.Kind.EMAIL_CHANGED, userId);
            }
            if (known.seenAt() == null) {
                // The first token read since ways in were kept: what the account already had, nothing new.
                return;
            }
            for (var change : changes(known, email, phone, ways)) {
                tell(userId, change, claims);
            }
        });
    }

    private void tell(UUID userId, Change change, SignInClaims claims) {
        var kind = switch (change.kind()) {
            case ADDED -> SecurityLog.Kind.WAY_IN_ADDED;
            case REMOVED -> SecurityLog.Kind.WAY_IN_REMOVED;
            case CHANGED -> SecurityLog.Kind.WAY_IN_CHANGED;
        };
        if (change.kind() == Kind.ADDED) {
            security.record(kind, userId, change.way().code());
        } else {
            var asked = permits.spend(userId, change.way());
            security.record(kind, userId, change.way().code() + (asked ? "" : "_unasked"));
            signOuts.elsewhere(
                    userId,
                    asked ? claims.authTime() : null,
                    "way_in_" + change.kind().code() + (asked ? "" : "_unasked"));
        }
        events.publishEvent(new WayInChanged(
                userId, ids.newId(), change.way().code(), change.kind().code(), Instant.now(clock)));
    }

    private boolean heldElsewhere(UUID userId, String phone) {
        return jdbc.sql("select exists (select 1 from identity.users where phone_number = :phone and id <> :id)")
                .param("phone", phone)
                .param("id", userId)
                .query(Boolean.class)
                .single();
    }

    private static @Nullable String lower(@Nullable String email) {
        return email == null ? null : email.toLowerCase(java.util.Locale.ROOT);
    }
}
