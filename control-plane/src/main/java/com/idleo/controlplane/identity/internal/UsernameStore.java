package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.identity.AdminNoticed;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.SecurityLog;
import com.idleo.controlplane.identity.UsernameChanged;
import com.idleo.controlplane.identity.Usernames;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Every account's username, and every name ever held (ADR 0077). {@code identity.usernames} is keyed by the name, so a
 * name is claimed by inserting its row: of two people racing for one, the database lets exactly one in, and a name that
 * was renamed away from, reset or taken with a deleted account is never anyone else's.
 */
@Component
class UsernameStore implements Usernames {

    /** How long a person keeps a name before they may change it again. */
    static final Duration BETWEEN_CHANGES = Duration.ofDays(30);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final SecurityLog security;
    private final AuditTrail audit;
    private final ApplicationEventPublisher events;
    private final UsernameGate gate;

    UsernameStore(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            Clock clock,
            SecurityLog security,
            AuditTrail audit,
            ApplicationEventPublisher events,
            UsernameGate gate) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
        this.security = security;
        this.audit = audit;
        this.events = events;
        this.gate = gate;
    }

    /** Whether a name can be had, as the person typing it is told; never who holds it. */
    sealed interface Check {
        record Available(String name) implements Check {}

        /** It's the asker's own name now. */
        record Yours(String name) implements Check {}

        record Taken(String name, List<String> suggestions) implements Check {}

        record Reserved(String name, List<String> suggestions) implements Check {}

        record Invalid(String name, String detail) implements Check {}
    }

    /** What choosing a name did. */
    sealed interface Choice {
        record Chosen(String name) implements Choice {}

        record Unchanged(String name) implements Choice {}

        record Taken(String name, List<String> suggestions) implements Choice {}

        record Reserved(String name, List<String> suggestions) implements Choice {}

        record Invalid(String name, String detail) implements Choice {}

        /** A change before 30 days have passed since the last: it may change from {@code from}. */
        record TooSoon(Instant from) implements Choice {}
    }

    /** One name an account held, newest first, for the console. */
    record Held(
            String name,
            Instant claimedAt,
            @Nullable Instant releasedAt,
            @Nullable String releasedBecause) {}

    private record Current(
            @Nullable String username, @Nullable Instant chosenAt, String status) {}

    Optional<String> of(UUID user) {
        return Optional.ofNullable(current(user).username());
    }

    /** When the account may next change its name; empty when it may now, or has none to change. */
    Optional<Instant> nextChange(UUID user) {
        var current = current(user);
        if (current.username() == null || current.chosenAt() == null) {
            return Optional.empty();
        }
        var from = current.chosenAt().plus(BETWEEN_CHANGES);
        return from.isAfter(Instant.now(clock)) ? Optional.of(from) : Optional.empty();
    }

    Check availability(UUID asker, String typed) {
        var name = UsernameRules.normalise(typed);
        var verdict = UsernameRules.judge(name);
        if (verdict == UsernameRules.Verdict.RESERVED) {
            return new Check.Reserved(name, suggestions(name, asker));
        }
        if (!verdict.allowed()) {
            return new Check.Invalid(name, verdict.detail());
        }
        if (name.equals(current(asker).username())) {
            return new Check.Yours(name);
        }
        if (claimed(List.of(name)).contains(name)) {
            return new Check.Taken(name, suggestions(name, asker));
        }
        return new Check.Available(name);
    }

    /**
     * Gives the account {@code typed}: its first name, a new one after a reset, or a change (30 days after the last). The
     * old name is retired for good. The caller has checked that a change comes from a fresh sign-in.
     */
    Choice choose(UUID user, String typed) {
        var name = UsernameRules.normalise(typed);
        var verdict = UsernameRules.judge(name);
        if (verdict == UsernameRules.Verdict.RESERVED) {
            return new Choice.Reserved(name, suggestions(name, user));
        }
        if (!verdict.allowed()) {
            return new Choice.Invalid(name, verdict.detail());
        }
        var choice = transactions.execute(status -> {
            var now = Instant.now(clock);
            var current = jdbc.sql("select username, username_chosen_at, status from identity.users where id = :id"
                            + " for update")
                    .param("id", user)
                    .query((rs, n) -> new Current(
                            rs.getString("username"),
                            rs.getTimestamp("username_chosen_at") == null
                                    ? null
                                    : rs.getTimestamp("username_chosen_at").toInstant(),
                            rs.getString("status")))
                    .single();
            if (name.equals(current.username())) {
                return (Choice) new Choice.Unchanged(name);
            }
            if (current.username() != null
                    && current.chosenAt() != null
                    && current.chosenAt().plus(BETWEEN_CHANGES).isAfter(now)) {
                return new Choice.TooSoon(current.chosenAt().plus(BETWEEN_CHANGES));
            }
            var claimed = jdbc.sql("""
                            insert into identity.usernames (name, user_id, claimed_at) values (:name, :user, :now)
                            on conflict (name) do nothing
                            """)
                    .param("name", name)
                    .param("user", user)
                    .param("now", Timestamp.from(now))
                    .update();
            if (claimed == 0) {
                return new Choice.Taken(name, List.of());
            }
            if (current.username() != null) {
                release(current.username(), "renamed", now);
            }
            jdbc.sql("""
                            update identity.users
                            set username = :name, username_chosen_at = :now, updated_at = :now, version = version + 1
                            where id = :id
                            """)
                    .param("name", name)
                    .param("now", Timestamp.from(now))
                    .param("id", user)
                    .update();
            var first = current.username() == null;
            security.record(first ? SecurityLog.Kind.USERNAME_CHOSEN : SecurityLog.Kind.USERNAME_CHANGED, user);
            if (!first || wasReset(user)) {
                events.publishEvent(new UsernameChanged(user, current.username(), name, now));
            }
            return new Choice.Chosen(name);
        });
        if (choice instanceof Choice.Taken taken) {
            // Asked outside the transaction that lost the race, so the suggestions see the winner's name.
            return new Choice.Taken(taken.name(), suggestions(name, user));
        }
        if (choice instanceof Choice.Chosen) {
            gate.knowsNameOf(user);
        }
        return choice;
    }

    /**
     * Trust & Safety resets an abusive or impersonating name (ADR 0077): it's retired for good, the account chooses a new
     * one at its next request, and the person is told why. False when the account holds no name.
     */
    boolean reset(UUID user, String reason, AuditTrail.Actor admin) {
        var done = transactions.execute(status -> {
            var now = Instant.now(clock);
            var name = jdbc.sql("select username from identity.users where id = :id for update")
                    .param("id", user)
                    .query(String.class)
                    .optional();
            if (name.isEmpty()) {
                return false;
            }
            release(name.get(), "renamed_by_admin", now);
            jdbc.sql("""
                            update identity.users
                            set username = null, username_chosen_at = null, updated_at = :now, version = version + 1
                            where id = :id
                            """).param("now", Timestamp.from(now)).param("id", user).update();
            security.record(SecurityLog.Kind.USERNAME_RESET, user);
            audit.record(new AuditTrail.Entry(
                    admin,
                    "user.username_reset",
                    "user",
                    user.toString(),
                    reason.strip(),
                    Map.of("username", name.get()),
                    Map.of()));
            events.publishEvent(new UsernameChanged(user, name.get(), null, now));
            events.publishEvent(new AdminNoticed(
                    user,
                    "username-reset:" + user + ":" + name.get(),
                    "Choose a new username",
                    "Your username @" + name.get() + " broke our rules, so it was reset. Choose a new one the next time"
                            + " you open IdleO. Why: " + reason.strip(),
                    "/username/"));
            return true;
        });
        gate.forget(user);
        return Boolean.TRUE.equals(done);
    }

    /** Every name the account has held, newest first. */
    List<Held> history(UUID user) {
        return jdbc.sql("""
                        select name, claimed_at, released_at, released_because from identity.usernames
                        where user_id = :user order by claimed_at desc
                        """)
                .param("user", user)
                .query((rs, n) -> new Held(
                        rs.getString("name"),
                        rs.getTimestamp("claimed_at").toInstant(),
                        rs.getTimestamp("released_at") == null
                                ? null
                                : rs.getTimestamp("released_at").toInstant(),
                        rs.getString("released_because")))
                .list();
    }

    @Override
    public Map<UUID, Shown> shown(Collection<UUID> accounts) {
        var shown = new HashMap<UUID, Shown>();
        if (accounts.isEmpty()) {
            return shown;
        }
        jdbc.sql("select id, username, status from identity.users where id in (:ids)")
                .param("ids", List.copyOf(new LinkedHashSet<>(accounts)))
                .query((rs, n) -> {
                    var id = rs.getObject("id", UUID.class);
                    var erased = rs.getString("status").equals(UserStatus.ERASED.dbValue());
                    return new Shown(id, erased ? null : rs.getString("username"), erased);
                })
                .list()
                .forEach(one -> shown.put(one.account(), one));
        for (var account : accounts) {
            shown.putIfAbsent(account, new Shown(account, null, true));
        }
        return shown;
    }

    /**
     * Up to three free names like {@code name}: its first letter after the person's display name's initial ({@code
     * nikki.k}), or two digits ({@code nikki_21}). Each is allowed by the rules and free when asked.
     */
    List<String> suggestions(String name, UUID asker) {
        var base = stem(name);
        var candidates = new LinkedHashSet<String>();
        initial(asker).ifPresent(letter -> candidates.add(base + "." + letter));
        var random = ThreadLocalRandom.current();
        while (candidates.size() < 8) {
            candidates.add(base + "_" + (10 + random.nextInt(90)));
            candidates.add(base + (10 + random.nextInt(90)));
            candidates.add(base + "." + (char) ('a' + random.nextInt(26)));
        }
        var allowed = candidates.stream()
                .filter(candidate -> UsernameRules.judge(candidate).allowed())
                .toList();
        var taken = claimed(allowed);
        var free = new ArrayList<String>();
        for (var candidate : allowed) {
            if (!taken.contains(candidate) && free.size() < 3) {
                free.add(candidate);
            }
        }
        return free;
    }

    /** What a suggestion starts from: the name's allowed letters, from its first letter, short enough for a suffix. */
    private static String stem(String name) {
        var kept =
                name.replaceAll("[^a-z0-9._]", "").replaceAll("[._]{2,}", "_").replaceAll("^[^a-z]+", "");
        kept = kept.replaceAll("[._]+$", "");
        if (kept.length() > UsernameRules.LONGEST - 3) {
            kept = kept.substring(0, UsernameRules.LONGEST - 3).replaceAll("[._]+$", "");
        }
        return kept.length() < 2 ? "user" : kept;
    }

    /** The first letter of the last word of the person's display name, when it's a-z. */
    private Optional<Character> initial(UUID user) {
        return jdbc.sql("select display_name from identity.users where id = :id")
                .param("id", user)
                .query(String.class)
                .optional()
                .map(String::strip)
                .filter(display -> !display.isEmpty())
                .map(display -> display.substring(display.lastIndexOf(' ') + 1))
                .map(last -> Character.toLowerCase(last.charAt(0)))
                .filter(letter -> letter >= 'a' && letter <= 'z');
    }

    private java.util.Set<String> claimed(Collection<String> names) {
        if (names.isEmpty()) {
            return java.util.Set.of();
        }
        return java.util.Set.copyOf(jdbc.sql("select name from identity.usernames where name in (:names)")
                .param("names", List.copyOf(names))
                .query(String.class)
                .list());
    }

    private void release(String name, String because, Instant now) {
        jdbc.sql("""
                        update identity.usernames set released_at = :now, released_because = :because
                        where name = :name and released_at is null
                        """)
                .param("now", Timestamp.from(now))
                .param("because", because)
                .param("name", name)
                .update();
    }

    private boolean wasReset(UUID user) {
        return jdbc.sql("""
                        select exists (select 1 from identity.usernames
                                       where user_id = :user and released_because = 'renamed_by_admin')
                        """).param("user", user).query(Boolean.class).single();
    }

    private Current current(UUID user) {
        return jdbc.sql("select username, username_chosen_at, status from identity.users where id = :id")
                .param("id", user)
                .query((rs, n) -> new Current(
                        rs.getString("username"),
                        rs.getTimestamp("username_chosen_at") == null
                                ? null
                                : rs.getTimestamp("username_chosen_at").toInstant(),
                        rs.getString("status")))
                .optional()
                .orElse(new Current(null, null, "active"));
    }
}
