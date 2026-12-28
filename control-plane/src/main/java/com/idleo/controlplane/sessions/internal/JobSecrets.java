package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ApiProblem.FieldError;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.sessions.CreateSessionRequest.SecretUse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Renters' named secrets for their jobs (ADR 0088). A value is written here, sealed, and leaves in one way: inside the
 * StartSession of a job that names it, as that is delivered ({@link #forJob}). Nothing shows it again, not to its owner, a key
 * or an admin; everything else knows it by name.
 *
 * <p>A live session's secrets are always there: one it names can be given a new value, which its next start gets, but not
 * deleted until the session ends.
 */
@Component
class JobSecrets {

    /** The most one person keeps. */
    static final int MOST_KEPT = 20;
    /** The most one job gets; the runner takes no more. */
    static final int MOST_FOR_A_JOB = 10;

    /** Shorter than this, a value couldn't be hidden in a log without hiding ordinary words. */
    static final int SHORTEST = 8;

    static final int LONGEST_BYTES = 8 * 1024;

    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    /** Names a job, its shell or its GPU already gives a meaning to: a secret of that name would change what runs. */
    private static final Pattern TAKEN = Pattern.compile(
            "PATH|HOME|SHELL|USER|LOGNAME|HOSTNAME|PWD|OLDPWD|TMPDIR|LANG|TERM|IFS|ENV|BASH_.*|PS[0-9]|SHELLOPTS|LC_.*|LD_.*"
                    + "|SESSION_.*|IDLEO_.*|CUDA_.*|NVIDIA_.*|PYTHON.*|PIP_.*|HTTPS?_PROXY|NO_PROXY");

    private final JdbcClient jdbc;
    private final SecretSeal seal;
    private final IdGenerator ids;
    private final Clock clock;

    JobSecrets(JdbcClient jdbc, SecretSeal seal, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.seal = seal;
        this.ids = ids;
        this.clock = clock;
    }

    /** What anyone, its owner included, sees of a secret. */
    record SavedSecret(
            String name,
            Instant createdAt,
            Instant setAt,
            @Nullable Instant lastUsedAt) {}

    /** One a job is started with. */
    record Opened(String name, String value, boolean variable) {
        @Override
        public String toString() {
            return "Opened[name=" + name + ", value=(never printed), variable=" + variable + "]";
        }
    }

    boolean available() {
        return seal.available();
    }

    List<SavedSecret> of(UUID userId) {
        return jdbc.sql("""
                        select name, created_at, set_at, last_used_at from sessions.secrets
                        where user_id = :user order by name
                        """)
                .param("user", userId)
                .query((rs, n) -> new SavedSecret(
                        rs.getString("name"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("set_at").toInstant(),
                        rs.getTimestamp("last_used_at") == null
                                ? null
                                : rs.getTimestamp("last_used_at").toInstant()))
                .list();
    }

    /** Saves a secret under {@code name}, in place of the one there, if there is. No refusal repeats the value. */
    @Transactional
    public SavedSecret set(UUID userId, String name, String value) {
        if (!seal.available()) {
            throw ApiProblem.of(Problem.SECRETS_UNAVAILABLE, "Secrets can't be saved yet.");
        }
        nameProblem(name).ifPresent(why -> {
            throw ApiProblem.invalid("name", why);
        });
        if (value.length() < SHORTEST) {
            throw ApiProblem.invalid(
                    "value",
                    "must be at least " + SHORTEST + " characters: a shorter one couldn't be hidden in a job's log.");
        }
        if (value.getBytes(StandardCharsets.UTF_8).length > LONGEST_BYTES) {
            throw ApiProblem.invalid("value", "must be at most " + LONGEST_BYTES / 1024 + " KB.");
        }
        if (value.indexOf('\0') >= 0 || value.isBlank()) {
            throw ApiProblem.invalid("value", "can't be blank or hold a null character.");
        }
        // One person's saves one at a time, so two at once can't both be the last that fits.
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended('sessions.secrets/' || :user, 0))")
                .param("user", userId.toString())
                .query((rs, n) -> 1)
                .single();
        var now = Timestamp.from(Instant.now(clock));
        var existing = jdbc.sql("select id from sessions.secrets where user_id = :user and name = :name")
                .param("user", userId)
                .param("name", name)
                .query(UUID.class)
                .optional();
        if (existing.isPresent()) {
            jdbc.sql("update sessions.secrets set sealed = :sealed, set_at = :now where id = :id")
                    .param("sealed", seal.seal(userId, existing.get(), value))
                    .param("now", now)
                    .param("id", existing.get())
                    .update();
        } else {
            if (of(userId).size() >= MOST_KEPT) {
                throw ApiProblem.of(
                        Problem.TOO_MANY_SECRETS,
                        "You have " + MOST_KEPT + " secrets, the most an account keeps. Delete one you no longer use.");
            }
            var id = ids.newId();
            jdbc.sql("""
                            insert into sessions.secrets (id, user_id, name, sealed, created_at, set_at)
                            values (:id, :user, :name, :sealed, :now, :now)
                            """)
                    .param("id", id)
                    .param("user", userId)
                    .param("name", name)
                    .param("sealed", seal.seal(userId, id, value))
                    .param("now", now)
                    .update();
        }
        return of(userId).stream()
                .filter(kept -> kept.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    /** Deletes one: refused while a session that hasn't ended names it, since a move to another laptop would need it. */
    @Transactional
    public void delete(UUID userId, String name) {
        // Before the sessions are looked at: a booking that names it holds it until that booking is there to see.
        var id = jdbc.sql("select id from sessions.secrets where user_id = :user and name = :name for update")
                .param("user", userId)
                .param("name", name)
                .query(UUID.class)
                .optional()
                .orElseThrow(() -> ApiProblem.of(Problem.NOT_FOUND, "No such secret."));
        boolean inUse = jdbc.sql("""
                        select exists (select 1 from sessions.sessions
                                       where renter_id = :user and state not in (:final)
                                         and secrets @> jsonb_build_array(jsonb_build_object('name', cast(:name as text))))
                        """)
                .param("user", userId)
                .param("final", SessionState.finalNames())
                .param("name", name)
                .query(Boolean.class)
                .single();
        if (inUse) {
            throw ApiProblem.of(
                    Problem.SECRET_IN_USE,
                    name + " is given to a session that hasn't ended. Stop it first, or revoke the token where you made"
                            + " it: that stops it working everywhere at once.");
        }
        jdbc.sql("delete from sessions.secrets where id = :id").param("id", id).update();
    }

    /**
     * The secrets a booking names, checked: each the renter's own, each once. A variable needs a command of ours or the
     * renter's to start through ({@code shell}): an image left to run its own entrypoint gets files only.
     */
    List<SecretUse> check(UUID renterId, @Nullable List<SecretUse> given, boolean shell) {
        if (given == null || given.isEmpty()) {
            return List.of();
        }
        if (given.size() > MOST_FOR_A_JOB) {
            throw ApiProblem.invalid("secrets", "a job gets at most " + MOST_FOR_A_JOB + " secrets.");
        }
        var kept = new HashSet<String>();
        of(renterId).forEach(secret -> kept.add(secret.name()));
        Set<String> named = new HashSet<>();
        var errors = new ArrayList<FieldError>();
        var uses = new ArrayList<SecretUse>();
        for (int i = 0; i < given.size(); i++) {
            var use = given.get(i);
            var field = "secrets[" + i + "]";
            if (use == null || use.name() == null || !kept.contains(use.name())) {
                // The name isn't repeated: a value pasted in its place would be.
                errors.add(new FieldError(field + ".name", "isn't one of your secrets. Save it on Account first."));
                continue;
            }
            if (!named.add(use.name())) {
                errors.add(new FieldError(field + ".name", "is named twice."));
            }
            boolean variable = Boolean.TRUE.equals(use.variable());
            if (variable && !shell) {
                errors.add(new FieldError(
                        field + ".variable",
                        "needs a command: an image that runs its own gets the file /run/secrets/" + use.name()
                                + " only."));
            }
            uses.add(new SecretUse(use.name(), variable));
        }
        if (!errors.isEmpty()) {
            throw ApiProblem.invalid("The secrets don't fit this booking.", errors);
        }
        return uses;
    }

    /** Holds the named secrets for the rest of the booking's transaction, so none is deleted as it's booked. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void hold(UUID renterId, List<SecretUse> uses) {
        if (uses.isEmpty()) {
            return;
        }
        var held = jdbc.sql("""
                        select name from sessions.secrets where user_id = :user and name in (:names) order by name for share
                        """)
                .param("user", renterId)
                .param("names", uses.stream().map(SecretUse::name).toList())
                .query(String.class)
                .list();
        if (held.size() != uses.size()) {
            throw ApiProblem.invalid("secrets", "one of these secrets was just deleted.");
        }
    }

    /** The values a session's job starts with, opened for this one delivery and kept nowhere. */
    @Transactional(propagation = Propagation.SUPPORTS)
    public List<Opened> forJob(UUID renterId, List<SecretUse> uses) {
        var opened = new ArrayList<Opened>();
        for (var use : uses) {
            jdbc.sql("""
                            update sessions.secrets set last_used_at = :now where user_id = :user and name = :name
                            returning id, sealed
                            """)
                    .param("now", Timestamp.from(Instant.now(clock)))
                    .param("user", renterId)
                    .param("name", use.name())
                    .query((rs, n) -> new Opened(
                            use.name(),
                            seal.open(renterId, rs.getObject("id", UUID.class), rs.getBytes("sealed")),
                            Boolean.TRUE.equals(use.variable())))
                    .optional()
                    .ifPresent(opened::add);
        }
        return opened;
    }

    private static java.util.Optional<String> nameProblem(String name) {
        if (!NAME.matcher(name).matches()) {
            return java.util.Optional.of(
                    "must be capital letters, digits and _, starting with a letter, up to 64, such as HF_TOKEN.");
        }
        if (TAKEN.matcher(name).matches()) {
            return java.util.Optional.of("is a name jobs already use for something else. Choose another.");
        }
        return java.util.Optional.empty();
    }
}
