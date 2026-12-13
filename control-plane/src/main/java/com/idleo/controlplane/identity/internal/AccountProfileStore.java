package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.AccountCurrencyUse;
import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Problem;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Currency;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Each account's country, currency, language and time zone (ADR 0066), from {@code identity.users}. */
@Component
class AccountProfileStore implements AccountProfiles {

    private final JdbcClient jdbc;

    private final Markets markets;
    private final ObjectProvider<AccountCurrencyUse> uses;
    private final Clock clock;

    AccountProfileStore(JdbcClient jdbc, @Lazy Markets markets, ObjectProvider<AccountCurrencyUse> uses, Clock clock) {
        this.markets = markets;
        this.uses = uses;
        this.clock = clock;
        this.jdbc = jdbc;
    }

    @Override
    public AccountProfile of(UUID userId) {
        return of(java.util.List.of(userId)).get(userId);
    }

    @Override
    public Map<UUID, AccountProfile> of(Collection<UUID> userIds) {
        var profiles = new HashMap<UUID, AccountProfile>();
        if (userIds.isEmpty()) {
            return profiles;
        }
        userIds.forEach(userId -> profiles.put(userId, AccountProfile.INDIA));
        jdbc.sql("select id, country, currency, language, time_zone from identity.users"
                        + " where id = any(cast(:ids as uuid[]))")
                // One array, not a parameter each: there are more accounts than a statement may have parameters.
                .param("ids", userIds.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")))
                .query(rs -> {
                    profiles.put(
                            rs.getObject("id", UUID.class),
                            new AccountProfile(
                                    rs.getString("country"),
                                    Currency.getInstance(rs.getString("currency")),
                                    Locale.forLanguageTag(rs.getString("language")),
                                    ZoneId.of(rs.getString("time_zone"))));
                });
        return profiles;
    }

    @Override
    public Set<ZoneId> zones() {
        // A step down users_by_time_zone for each zone in use, rather than a read of every account.
        return jdbc.sql("""
                        with recursive zones (zone) as (
                            (select time_zone from identity.users order by time_zone limit 1)
                            union all
                            select (select u.time_zone from identity.users u where u.time_zone > zones.zone
                                    order by u.time_zone limit 1)
                            from zones where zones.zone is not null)
                        select zone from zones where zone is not null
                        """).query(String.class).set().stream().map(ZoneId::of).collect(Collectors.toSet());
    }

    /** Whether the person has said which country they're in. */
    boolean said(UUID userId) {
        return jdbc.sql("select country_said_at is not null from identity.users where id = :id")
                .param("id", userId)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    /**
     * The person said where they are (ADR 0066): their currency and default language are their country's. {@code looksLike}
     * is the country their address looked like, kept the first time as a signal for an admin, never as proof.
     *
     * @throws ApiProblem country-not-open when nothing is open there; country-change-refused while money of theirs is in
     *     another currency
     */
    @Transactional
    public AccountProfile move(UUID userId, String country, @Nullable String looksLike) {
        Markets.Market market;
        try {
            market = markets.of(country);
        } catch (IllegalArgumentException unknown) {
            throw ApiProblem.invalid("country", "isn't a country's two-letter code.");
        }
        if (!market.open()) {
            throw Markets.notOpen(country);
        }
        var before = jdbc.sql("select currency, country from identity.users where id = :id for update")
                .param("id", userId)
                .query((rs, n) -> new String[] {rs.getString("currency"), rs.getString("country")})
                .single();
        boolean otherCurrency = !before[0].equals(market.currency().getCurrencyCode());
        if (!before[1].equals(country)) {
            for (var use : uses.orderedStream().toList()) {
                use.inUse(userId).ifPresent(why -> {
                    throw ApiProblem.of(Problem.COUNTRY_CHANGE_REFUSED, why);
                });
            }
        }
        jdbc.sql("""
                        update identity.users
                        set country = :country, currency = :currency,
                            language = case when country_said_at is null then :language else language end,
                            country_said_at = coalesce(country_said_at, :now),
                            sign_up_country = coalesce(sign_up_country, :looksLike),
                            updated_at = :now, version = version + 1
                        where id = :id
                        """)
                .param("country", country)
                .param("currency", market.currency().getCurrencyCode())
                .param("language", market.language().toLanguageTag())
                .param("looksLike", looksLike)
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("id", userId)
                .update();
        if (otherCurrency) {
            uses.orderedStream().forEach(use -> use.changed(userId, market.currency()));
        }
        return of(userId);
    }

    /** How the person reads: their language and their time zone, whichever is given. */
    @Transactional
    public void reads(UUID userId, @Nullable Locale language, @Nullable ZoneId zone) {
        jdbc.sql("""
                        update identity.users
                        set language = coalesce(:language, language), time_zone = coalesce(:zone, time_zone),
                            updated_at = :now, version = version + 1
                        where id = :id
                        """)
                .param("language", language == null ? null : language.toLanguageTag())
                .param("zone", zone == null ? null : zone.getId())
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("id", userId)
                .update();
    }
}
