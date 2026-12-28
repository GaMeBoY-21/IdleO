package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.identity.ApiKeyMade;
import com.idleo.controlplane.identity.ApiKeyUnused;
import com.idleo.controlplane.identity.SecurityLog;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * API keys (ADR 0025): made, listed, revoked and checked. A key's secret exists only in the answer that creates it;
 * the table holds its hash. At most {@value #MAX_ACTIVE} keys a person still work, counted under the person's
 * row lock so two creates at once can't pass the limit. {@code last_used_at} is written at most once a minute, so
 * requests aren't writes.
 */
@Service
class ApiKeyStore {

    static final int MAX_ACTIVE = 20;
    static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);
    /** A key that still opens the account at {@code :now}. */
    private static final String ALIVE = "revoked_at is null and (expires_at is null or expires_at > :now)";

    enum Via {
        WEB("web"),
        CLI_LOGIN("cli-login");

        final String dbValue;

        Via(String dbValue) {
            this.dbValue = dbValue;
        }
    }

    /** A key as the person sees it in a list: never its secret. */
    record Key(
            UUID id,
            String name,
            String displayPrefix,
            KeyAccess access,
            String createdVia,
            Instant createdAt,
            @Nullable Instant lastUsedAt,
            @Nullable String lastUsedCountry,
            @Nullable Instant expiresAt,
            @Nullable Money perMonth) {}

    /** When a key stops working and what its sessions may cost a month; null for no end and no limit. */
    record Bounds(@Nullable Instant expiresAt, @Nullable Money perMonth) {
        static final Bounds NONE = new Bounds(null, null);
    }

    /** A new key, with the one copy of its secret there will ever be. */
    record Created(Key key, String secret) {}

    /** The key a request was made with, and its owner's status. */
    record Use(
            UUID keyId,
            UUID userId,
            KeyAccess access,
            @Nullable Money perMonth,
            UserStatus userStatus) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final SecurityLog security;
    private final ApplicationEventPublisher events;
    private final SecureRandom random = new SecureRandom();

    ApiKeyStore(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            IdGenerator ids,
            Clock clock,
            SecurityLog security,
            ApplicationEventPublisher events) {
        this.events = events;
        this.security = security;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
    }

    /** A new key, or empty when the person already has {@value #MAX_ACTIVE} that still work. */
    Optional<Created> create(UUID userId, String name, KeyAccess access, Bounds bounds, Via via) {
        return transactions.execute(status -> {
            jdbc.sql("select id from identity.users where id = :id for update")
                    .param("id", userId)
                    .query(UUID.class)
                    .single();
            int active = jdbc.sql("select count(*) from identity.api_keys where user_id = :user and " + ALIVE)
                    .param("user", userId)
                    .param("now", Timestamp.from(Instant.now(clock)))
                    .query(Integer.class)
                    .single();
            if (active >= MAX_ACTIVE) {
                return Optional.<Created>empty();
            }
            var secret = ApiKeySecrets.generate(random);
            var key = new Key(
                    ids.newId(),
                    name,
                    ApiKeySecrets.displayPrefix(secret),
                    access,
                    via.dbValue,
                    Instant.now(clock),
                    null,
                    null,
                    bounds.expiresAt(),
                    bounds.perMonth());
            jdbc.sql("""
                            insert into identity.api_keys
                                (id, user_id, name, scope, scopes, key_hash, display_prefix, created_via, created_at,
                                 expires_at, month_limit, month_limit_currency)
                            values (:id, :user, :name, :scope, string_to_array(:scopes, ' '), :hash, :prefix, :via,
                                    :now, :expiresAt, :limit, :currency)
                            """)
                    .param("id", key.id())
                    .param("user", userId)
                    .param("name", name)
                    .param("scope", access.kind().dbValue())
                    .param("scopes", access.kind() == KeyAccess.Kind.CUSTOM ? String.join(" ", access.codes()) : null)
                    .param("hash", ApiKeySecrets.hash(secret))
                    .param("prefix", key.displayPrefix())
                    .param("via", key.createdVia())
                    .param("now", Timestamp.from(key.createdAt()))
                    .param("expiresAt", bounds.expiresAt() == null ? null : Timestamp.from(bounds.expiresAt()))
                    .param(
                            "limit",
                            bounds.perMonth() == null ? null : bounds.perMonth().minorUnits())
                    .param(
                            "currency",
                            bounds.perMonth() == null ? null : bounds.perMonth().currencyCode())
                    .update();
            if (via == Via.WEB) {
                // A command line's was told when it was approved (NewDevices).
                events.publishEvent(new ApiKeyMade(userId, key.id(), name, key.createdAt()));
            }
            security.record(SecurityLog.Kind.API_KEY_CREATED, userId, via.dbValue);
            return Optional.of(new Created(key, secret));
        });
    }

    /** The person's keys that aren't revoked, newest first. */
    List<Key> list(UUID userId) {
        return jdbc.sql("""
                        select id, name, display_prefix, scope, scopes, created_via, created_at, last_used_at,
                               last_used_country, expires_at, month_limit, month_limit_currency
                        from identity.api_keys where user_id = :user and revoked_at is null
                        order by created_at desc, id desc
                        """)
                .param("user", userId)
                .query((rs, row) -> new Key(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("display_prefix"),
                        access(rs),
                        rs.getString("created_via"),
                        rs.getTimestamp("created_at").toInstant(),
                        instant(rs, "last_used_at"),
                        rs.getString("last_used_country"),
                        instant(rs, "expires_at"),
                        perMonth(rs)))
                .list();
    }

    /** Revokes one of the person's keys; false when they have no such key. Revoking it again changes nothing. */
    boolean revoke(UUID userId, UUID keyId) {
        var now = Timestamp.from(Instant.now(clock));
        int revoked = jdbc.sql("""
                        update identity.api_keys set revoked_at = :now
                        where id = :id and user_id = :user and revoked_at is null
                        """)
                .param("now", now)
                .param("id", keyId)
                .param("user", userId)
                .update();
        if (revoked == 1) {
            security.record(SecurityLog.Kind.API_KEY_REVOKED, userId);
        }
        return jdbc.sql("select count(*) from identity.api_keys where id = :id and user_id = :user")
                        .param("id", keyId)
                        .param("user", userId)
                        .query(Integer.class)
                        .single()
                == 1;
    }

    /**
     * Revokes every key of the person's made at or after {@code since}, in the caller's transaction: those a recycled
     * number's new holder could have made (ADR 0068). How many it revoked.
     */
    int revokeMadeSince(UUID userId, Instant since) {
        int revoked = jdbc.sql("""
                        update identity.api_keys set revoked_at = :now
                        where user_id = :user and created_at >= :since and revoked_at is null
                        """)
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("user", userId)
                .param("since", Timestamp.from(since))
                .update();
        for (int i = 0; i < revoked; i++) {
            security.record(SecurityLog.Kind.API_KEY_REVOKED, userId);
        }
        return revoked;
    }

    /**
     * The key behind a bearer value, if it's one that isn't revoked or past its end; marks it used, from {@code country} when that's
     * known, at most once a minute.
     */
    Optional<Use> use(String secret, @Nullable String country) {
        var found = jdbc.sql("""
                        select k.id, k.user_id, k.scope, k.scopes, k.month_limit, k.month_limit_currency, k.last_used_at,
                               u.status
                        from identity.api_keys k join identity.users u on u.id = k.user_id
                        where k.key_hash = :hash and k.revoked_at is null
                          and (k.expires_at is null or k.expires_at > :now)
                        """)
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("hash", ApiKeySecrets.hash(secret))
                .query((rs, row) -> new Found(
                        new Use(
                                rs.getObject("id", UUID.class),
                                rs.getObject("user_id", UUID.class),
                                access(rs),
                                perMonth(rs),
                                UserStatus.fromDb(rs.getString("status"))),
                        instant(rs, "last_used_at")))
                .optional();
        found.ifPresent(key -> touch(key, country));
        return found.map(Found::use);
    }

    private void touch(Found found, @Nullable String country) {
        var now = Instant.now(clock);
        var cutoff = now.minus(TOUCH_INTERVAL);
        if (found.lastUsedAt() != null && found.lastUsedAt().isAfter(cutoff)) {
            return;
        }
        jdbc.sql("""
                        update identity.api_keys
                        set last_used_at = :now, last_used_country = :country, unused_told_at = null
                        where id = :id and (last_used_at is null or last_used_at <= :cutoff)
                        """)
                .param("now", Timestamp.from(now))
                .param("cutoff", Timestamp.from(cutoff))
                .param("country", country)
                .param("id", found.use().keyId())
                .update();
    }

    private record Found(Use use, @Nullable Instant lastUsedAt) {}

    /** Whether the key still opens the account: not revoked, not past its end date, and its owner's account not held. */
    boolean alive(UUID keyId) {
        return jdbc.sql("""
                                select count(*) from identity.api_keys k join identity.users u on u.id = k.user_id
                                where k.id = :id and k.revoked_at is null
                                  and (k.expires_at is null or k.expires_at > :now) and u.status in ('waiting', 'active')
                                """)
                        .param("id", keyId)
                        .param("now", Timestamp.from(Instant.now(clock)))
                        .query(Integer.class)
                        .single()
                == 1;
    }

    /**
     * Tells the owner of each key nobody has used for {@code unusedAfter}, once until it's used again (ADR 0088). A hundred at a
     * time, each told in the transaction that marks it.
     */
    int tellUnused(Duration unusedAfter) {
        var now = Instant.now(clock);
        return Objects.requireNonNull(transactions.execute(status -> {
            var unused = jdbc.sql("""
                            update identity.api_keys set unused_told_at = :now where id in (
                                select id from identity.api_keys
                                where revoked_at is null and unused_told_at is null
                                  and (expires_at is null or expires_at > :now)
                                  and coalesce(last_used_at, created_at) <= :before
                                order by id limit 100 for update skip locked)
                            returning id, user_id, name, coalesce(last_used_at, created_at) as since
                            """)
                    .param("now", Timestamp.from(now))
                    .param("before", Timestamp.from(now.minus(unusedAfter)))
                    .query((rs, row) -> new ApiKeyUnused(
                            rs.getObject("user_id", UUID.class),
                            rs.getObject("id", UUID.class),
                            rs.getString("name"),
                            rs.getTimestamp("since").toInstant()))
                    .list();
            unused.forEach(events::publishEvent);
            return unused.size();
        }));
    }

    private static KeyAccess access(ResultSet rs) throws SQLException {
        var scopes = rs.getArray("scopes");
        return KeyAccess.fromDb(
                rs.getString("scope"), scopes == null ? List.of() : List.of((String[]) scopes.getArray()));
    }

    private static @Nullable Money perMonth(ResultSet rs) throws SQLException {
        var currency = rs.getString("month_limit_currency");
        return currency == null ? null : Money.of(rs.getLong("month_limit"), currency);
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        var at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }
}
