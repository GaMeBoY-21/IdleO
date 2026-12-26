package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.identity.AdminNoticed;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.InviteCredits;
import com.idleo.controlplane.identity.Side;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Invite codes (ADR 0024): operators make them, a waiting user spends one to become active. A code unlocks renting,
 * hosting or both (ADR 0058), and an active person may spend a second to unlock the side they haven't.
 *
 * <ul>
 *   <li>A code is stored only as a hash, is used once and may expire.
 *   <li>A user may try {@value #MAX_ATTEMPTS} codes an hour. Every try counts, and is kept even when it
 *       fails; the count and the new try are made under the user's row lock, so parallel requests can't
 *       slip past the limit.
 *   <li>Spending a code and activating the user are one transaction: the code is claimed by a conditional
 *       update, so two users can't spend the same code.
 *   <li>A code may bring free credit (ADR 0083), given in that same transaction through {@link InviteCredits}, once.
 *       If it can't be given the person still gets in: the credit is owed, its maker is told, and an admin gives it from
 *       the console.
 *   <li>A code nobody has used can be cancelled. It's marked expired too, so the release before refuses it as well.
 * </ul>
 *
 * <p>Neither a code nor a link with one is ever logged: an invite goes by its id.
 */
@Service
class InviteService {

    private static final Logger log = LoggerFactory.getLogger(InviteService.class);

    static final int MAX_ATTEMPTS = 5;
    static final Duration ATTEMPT_WINDOW = Duration.ofHours(1);

    enum Result {
        ACTIVATED,
        /** An active person unlocked the other side. */
        UNLOCKED,
        /** The person already has everything the code would unlock, or both sides: the code isn't used. */
        ALREADY_ACTIVE,
        INVALID,
        TOO_MANY_ATTEMPTS
    }

    /** What a code unlocks (ADR 0058). */
    enum Unlocks {
        RENTING(EnumSet.of(Side.RENTING)),
        HOSTING(EnumSet.of(Side.HOSTING)),
        BOTH(EnumSet.allOf(Side.class));

        private final Set<Side> sides;

        Unlocks(Set<Side> sides) {
            this.sides = sides;
        }

        Set<Side> sides() {
            return EnumSet.copyOf(sides);
        }

        String code() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Unlocks of(String code) {
            return valueOf(code.toUpperCase(Locale.ROOT));
        }
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final AuditTrail audit;
    private final CodeHashes hashes;
    private final UserSides sides;
    private final InviteCredits credits;
    private final ApplicationEventPublisher events;
    /** A savepoint in the caller's transaction, so credit that's refused undoes only itself. */
    private final TransactionTemplate nested;

    private final SecureRandom random = new SecureRandom();

    InviteService(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            IdGenerator ids,
            Clock clock,
            AuditTrail audit,
            CodeHashes hashes,
            UserSides sides,
            InviteCredits credits,
            ApplicationEventPublisher events) {
        this.credits = credits;
        this.events = events;
        this.nested = new TransactionTemplate(Objects.requireNonNull(transactions.getTransactionManager()));
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        this.hashes = hashes;
        this.sides = sides;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.audit = audit;
    }

    /** The most codes one request makes. */
    static final int MAX_COUNT = 200;

    /**
     * Makes {@code count} codes in one transaction and returns them, the only time they exist in the clear. The note
     * says who they're for, and is the audit row's reason; the row lists the codes' ids, never the codes.
     */
    Created create(int count, String note, Optional<Duration> expiresAfter, AuditTrail.Actor actor) {
        return create(count, note, expiresAfter, Unlocks.BOTH, actor);
    }

    /** The same, for codes that unlock {@code unlocks}. */
    Created create(int count, String note, Optional<Duration> expiresAfter, Unlocks unlocks, AuditTrail.Actor actor) {
        return create(count, note, expiresAfter, unlocks, null, actor);
    }

    /** How long a code that brings credit is good for: its credit counts against its maker's allowance meanwhile. */
    static final Duration WITH_CREDIT_FOR = Duration.ofDays(30);

    /**
     * One code that brings {@code credit} of free credit to whoever uses it, counted against what the admin may give without
     * another's approval from now (ADR 0083).
     *
     * @throws InviteCredits.Refused when it's more than they may give
     */
    Created createWithCredit(String note, Unlocks unlocks, Money credit, AuditTrail.Actor admin) {
        if (admin.userId() == null) {
            throw new IllegalArgumentException("only an admin makes an invite that brings credit");
        }
        if (!unlocks.sides().contains(Side.RENTING)) {
            throw new IllegalArgumentException("credit is for renting");
        }
        return create(1, note, Optional.of(WITH_CREDIT_FOR), unlocks, credit, admin);
    }

    private Created create(
            int count,
            String note,
            Optional<Duration> expiresAfter,
            Unlocks unlocks,
            @Nullable Money credit,
            AuditTrail.Actor actor) {
        if (count < 1 || count > MAX_COUNT) {
            throw new IllegalArgumentException("make from 1 to " + MAX_COUNT + " codes at a time");
        }
        if (note == null || note.isBlank()) {
            throw new IllegalArgumentException("invite codes need a note saying who they're for");
        }
        return transactions.execute(status -> {
            var now = Instant.now(clock);
            var expiresAt = expiresAfter.map(now::plus).orElse(null);
            var codes = new ArrayList<String>();
            var codeIds = new ArrayList<UUID>();
            while (codes.size() < count) {
                var code = InviteCodes.generate(random);
                var id = ids.newId();
                int inserted = jdbc.sql("""
                                insert into identity.invite_codes
                                    (id, code_hash, note, created_by, created_at, expires_at, unlocks, made_by,
                                     credit_paise, credit_currency)
                                values (:id, :hash, :note, :createdBy, :now, :expiresAt, :unlocks, :madeBy, :credit,
                                        :currency)
                                on conflict (code_hash) do nothing
                                """)
                        .param("id", id)
                        .param("hash", hashes.hash(CodeHashes.Kind.INVITE, code))
                        .param("note", note.strip())
                        .param("createdBy", actor.label())
                        .param("now", Timestamp.from(now))
                        .param("expiresAt", expiresAt == null ? null : Timestamp.from(expiresAt))
                        .param("unlocks", unlocks.code())
                        .param("madeBy", actor.userId())
                        .param("credit", credit == null ? null : credit.minorUnits())
                        .param("currency", credit == null ? null : credit.currencyCode())
                        .update();
                if (inserted == 1) {
                    if (credit != null) {
                        credits.keepRoom(
                                id, Objects.requireNonNull(actor.userId()), credit, Objects.requireNonNull(expiresAt));
                    }
                    codes.add(code);
                    codeIds.add(id);
                }
            }
            var after = new LinkedHashMap<String, Object>();
            after.put("count", count);
            after.put("unlocks", unlocks.code());
            after.put("expiresAt", expiresAt == null ? null : expiresAt.toString());
            if (credit != null) {
                after.put("creditPaise", credit.minorUnits());
            }
            after.put("ids", codeIds.stream().map(UUID::toString).toList());
            audit.record(new AuditTrail.Entry(
                    actor, "invite.create", "invite_code", codeIds.getFirst().toString(), note, null, after));
            return new Created(List.copyOf(codes), expiresAt);
        });
    }

    /** New codes, in the clear only here, and when they lapse (never, when null). */
    record Created(List<String> codes, @Nullable Instant expiresAt) {}

    /**
     * Tries {@code code} for this user: a waiting account becomes active with what the code unlocks; an active one gains the
     * side it unlocks that the account hasn't, and either gets the free credit it brings. The try is kept whatever the
     * result. A code that would unlock nothing new isn't used, and isn't a try.
     */
    Result activate(UUID userId, String code) {
        return transactions.execute(status -> {
            var now = Instant.now(clock);
            var userStatus = jdbc.sql("select status from identity.users where id = :id for update")
                    .param("id", userId)
                    .query(String.class)
                    .single();
            var waiting = userStatus.equals(UserStatus.WAITING.dbValue());
            if (!waiting && !userStatus.equals(UserStatus.ACTIVE.dbValue())) {
                return Result.ALREADY_ACTIVE;
            }
            var have = sides.of(userId, waiting);
            if (have.containsAll(EnumSet.allOf(Side.class))) {
                return Result.ALREADY_ACTIVE;
            }
            int recent = jdbc.sql("""
                            select count(*) from identity.activation_attempts
                            where user_id = :id and attempted_at > :since
                            """)
                    .param("id", userId)
                    .param("since", Timestamp.from(now.minus(ATTEMPT_WINDOW)))
                    .query(Integer.class)
                    .single();
            if (recent >= MAX_ATTEMPTS) {
                return Result.TOO_MANY_ATTEMPTS;
            }
            jdbc.sql("insert into identity.activation_attempts (id, user_id, attempted_at) values (:id, :user, :now)")
                    .param("id", ids.newId())
                    .param("user", userId)
                    .param("now", Timestamp.from(now))
                    .update();
            var found = jdbc.sql("""
                            select id, unlocks, made_by, credit_paise is not null as brings_credit
                            from identity.invite_codes
                            where code_hash = :hash and used_at is null and cancelled_at is null
                              and (expires_at is null or expires_at > :now)
                            for update
                            """)
                    .param("now", Timestamp.from(now))
                    .param("hash", hashes.hash(CodeHashes.Kind.INVITE, code))
                    .query((rs, row) -> new FoundCode(
                            rs.getObject("id", UUID.class),
                            Unlocks.of(rs.getString("unlocks")),
                            rs.getObject("made_by", UUID.class),
                            rs.getBoolean("brings_credit")))
                    .optional();
            if (found.isEmpty()) {
                return Result.INVALID;
            }
            var unlocked = found.get().unlocks().sides();
            unlocked.removeAll(have);
            if (unlocked.isEmpty()) {
                return Result.ALREADY_ACTIVE;
            }
            jdbc.sql("update identity.invite_codes set used_by = :user, used_at = :now where id = :id")
                    .param("user", userId)
                    .param("now", Timestamp.from(now))
                    .param("id", found.get().id())
                    .update();
            // Both sides at once is no rows, as every account had before codes had kinds; one side is its row.
            var all = EnumSet.copyOf(have);
            all.addAll(unlocked);
            if (!(waiting && all.containsAll(EnumSet.allOf(Side.class)))) {
                for (var side : unlocked) {
                    jdbc.sql("""
                                    insert into identity.user_sides (user_id, side, unlocked_at, code_id)
                                    values (:user, :side, :now, :code)
                                    """)
                            .param("user", userId)
                            .param("side", side.code())
                            .param("now", Timestamp.from(now))
                            .param("code", found.get().id())
                            .update();
                }
            }
            if (waiting) {
                jdbc.sql("""
                                update identity.users set status = 'active', updated_at = :now, version = version + 1
                                where id = :id
                                """)
                        .param("now", Timestamp.from(now))
                        .param("id", userId)
                        .update();
            }
            if (found.get().bringsCredit()) {
                giveCredit(found.get(), userId);
            }
            return waiting ? Result.ACTIVATED : Result.UNLOCKED;
        });
    }

    private record FoundCode(
            UUID id, Unlocks unlocks, @Nullable UUID madeBy, boolean bringsCredit) {}

    /** The credit the invite brings; or, if it can't be given, its maker told that it's owed. The person is in either way. */
    private void giveCredit(FoundCode invite, UUID userId) {
        try {
            nested.executeWithoutResult(status -> give(
                    invite.id(), userId, "free credit with their invite", AuditTrail.Actor.system("invite credit")));
        } catch (RuntimeException e) {
            log.warn("The free credit of invite {} couldn't be given, so it's owed", invite.id(), e);
            events.publishEvent(new AdminNoticed(
                    Objects.requireNonNull(invite.madeBy()),
                    "invite-credit-owed:" + invite.id(),
                    "An invite's free credit is owed",
                    "Someone you invited is in, but the free credit in their invite couldn't be added."
                            + " Invites shows it as owed, with a button to give it.",
                    "/admin/invites/"));
        }
    }

    private void give(UUID inviteId, UUID userId, String reason, AuditTrail.Actor actor) {
        credits.give(inviteId, userId, reason, actor);
        jdbc.sql("update identity.invite_codes set credit_given_at = :now where id = :id")
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("id", inviteId)
                .update();
    }

    /** Why an invite can't be cancelled, or its credit given, in words for an admin; nothing changed. */
    static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    private record Stored(
            @Nullable UUID usedBy,
            @Nullable Instant expiresAt,
            boolean cancelled,
            boolean bringsCredit,
            boolean given) {}

    /** The invite, held until the transaction ends; empty when there's none. */
    private Optional<Stored> held(UUID inviteId) {
        return jdbc.sql("""
                        select used_by, expires_at, cancelled_at is not null as cancelled,
                               credit_paise is not null as brings_credit, credit_given_at is not null as given
                        from identity.invite_codes where id = :id for update
                        """)
                .param("id", inviteId)
                .query((rs, row) -> new Stored(
                        rs.getObject("used_by", UUID.class),
                        rs.getTimestamp("expires_at") == null
                                ? null
                                : rs.getTimestamp("expires_at").toInstant(),
                        rs.getBoolean("cancelled"),
                        rs.getBoolean("brings_credit"),
                        rs.getBoolean("given")))
                .optional();
    }

    /** Cancels an invite nobody has used, giving its credit's room back; false when there's no such invite. */
    boolean cancel(UUID inviteId, String reason, AuditTrail.Actor actor) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var now = Instant.now(clock);
            var invite = held(inviteId).orElse(null);
            if (invite == null) {
                return false;
            }
            if (invite.usedBy() != null) {
                throw new Refused("Someone has used this invite, so it can't be cancelled.");
            }
            if (invite.cancelled()
                    || (invite.expiresAt() != null && !invite.expiresAt().isAfter(now))) {
                throw new Refused("This invite has already ended.");
            }
            jdbc.sql("update identity.invite_codes set cancelled_at = :now, expires_at = :now where id = :id")
                    .param("now", Timestamp.from(now))
                    .param("id", inviteId)
                    .update();
            if (invite.bringsCredit()) {
                credits.giveBackRoom(inviteId);
            }
            audit.record(new AuditTrail.Entry(
                    actor,
                    "invite.cancel",
                    "invite_code",
                    inviteId.toString(),
                    reason,
                    Map.of("state", "waiting"),
                    Map.of("state", "cancelled")));
            return true;
        }));
    }

    /**
     * Gives the credit a used invite still owes, now; false when there's no such invite.
     *
     * @throws Refused when it owes none
     * @throws InviteCredits.Refused when it can't be given yet, saying why
     */
    boolean giveOwed(UUID inviteId, String reason, AuditTrail.Actor actor) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var invite = held(inviteId).orElse(null);
            if (invite == null) {
                return false;
            }
            if (invite.usedBy() == null || !invite.bringsCredit() || invite.given()) {
                throw new Refused("This invite owes no free credit.");
            }
            give(inviteId, invite.usedBy(), reason, actor);
            return true;
        }));
    }
}
