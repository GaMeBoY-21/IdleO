package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Problem;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The gate before an SMS code (ADR 0068). The app asks here first, and asks the provider to send a code only when this
 * says yes:
 *
 * <ol>
 *   <li>the number is E.164 and its calling code is an open country's ({@link Markets#openCountryOfNumber});
 *   <li>not over {@code limits.phone-codes-per-number-per-hour}, {@code -per-device-per-hour} or {@code
 *       -per-address-per-hour}: 429 {@code rate-limited}, with when to retry;
 *   <li>not over {@code limits.phone-codes-per-day} in all, since midnight UTC: 503 {@code phone-codes-paused}, saying to
 *       use Google or email, until midnight; {@code identity.phone_codes.refused{reason=cap}} counts it and
 *       PhoneCodesCapReached fires.
 * </ol>
 *
 * Counted in PostgreSQL, not Valkey: every code costs money, and a limit that vanishes with a restart is none. Under one
 * advisory lock, so two asks at once can't both take the last place. Only keyed hashes are kept, for two days. The
 * answer never depends on whether the number has an account: nothing here looks one up.
 *
 * <p>The app is the only honest caller; a script could ask the provider straight away. Against that, the provider's own
 * gates hold: its SMS region policy (an allowlist of open countries), reCAPTCHA SMS defense and its per-number and
 * per-address quotas.
 *
 * <p>Its limits are the request limits' settings, enabled here too: {@link RequestLimitsConfiguration} exists only with a
 * web server, and an operator's command runs without one.
 */
@Service
@EnableConfigurationProperties(RequestLimitsProperties.class)
class PhoneCodes {

    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final Clock clock;
    private final RequestLimitsProperties limits;
    private final CodeHashes hashes;
    private final Markets markets;
    private final MeterRegistry registry;
    private final Map<String, Counter> refused = new ConcurrentHashMap<>();

    PhoneCodes(
            JdbcClient jdbc,
            IdGenerator ids,
            Clock clock,
            RequestLimitsProperties limits,
            CodeHashes hashes,
            @Lazy Markets markets,
            MeterRegistry registry) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
        this.limits = limits;
        this.hashes = hashes;
        this.markets = markets;
        this.registry = registry;
    }

    /** Lets the app ask for a code to {@code number}, or throws why not. */
    @Transactional
    void ask(String number, String device, String address) {
        if (!WaysIn.isE164(number)) {
            throw ApiProblem.invalid(
                    "phoneNumber", "must be a whole number with its country code, such as +919876543210.");
        }
        var market = markets.openCountryOfNumber(number);
        if (market.isEmpty()) {
            tally("country");
            throw ApiProblem.of(
                    Problem.COUNTRY_NOT_OPEN,
                    "IdleO isn't open in that number's country yet, so we can't send it a code. Use Google or email.");
        }
        var now = Instant.now(clock);
        // One ask at a time decides, so two can't both take the day's last place.
        jdbc.sql("select pg_advisory_xact_lock(hashtext('identity.phone-codes'))")
                .query((rs, n) -> 1)
                .list();
        var midnight = now.truncatedTo(ChronoUnit.DAYS).plus(Duration.ofDays(1));
        if (count(now.atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.DAYS).toInstant(), null, null)
                >= limits.phoneCodesPerDay()) {
            tally("cap");
            throw ApiProblem.of(
                            Problem.PHONE_CODES_PAUSED,
                            "We can't send more sign-in codes today. Use Google or email for now.")
                    .retryAfter(Duration.between(now, midnight));
        }
        var numberHash = hashes.hashAsIs(CodeHashes.Kind.PHONE_NUMBER, number);
        var deviceHash = hashes.hashAsIs(CodeHashes.Kind.DEVICE, device);
        var addressHash = hashes.hashAsIs(CodeHashes.Kind.ADDRESS, address);
        var hourAgo = now.minus(Duration.ofHours(1));
        limit(
                "number",
                count(hourAgo, "number_hash", numberHash),
                limits.phoneCodesPerNumberPerHour(),
                "number_hash",
                numberHash,
                now);
        limit(
                "device",
                count(hourAgo, "device_hash", deviceHash),
                limits.phoneCodesPerDevicePerHour(),
                "device_hash",
                deviceHash,
                now);
        limit(
                "address",
                count(hourAgo, "address_hash", addressHash),
                limits.phoneCodesPerAddressPerHour(),
                "address_hash",
                addressHash,
                now);
        jdbc.sql("""
                        insert into identity.phone_code_requests
                            (id, asked_at, number_hash, device_hash, address_hash, country)
                        values (:id, :at, :number, :device, :address, :country)
                        """)
                .param("id", ids.newId())
                .param("at", Timestamp.from(now))
                .param("number", numberHash)
                .param("device", deviceHash)
                .param("address", addressHash)
                .param("country", market.get().country())
                .update();
    }

    /** Over a limit: 429, retrying when the oldest of the hour's asks is an hour old. */
    private void limit(String what, long asked, int limit, String column, byte[] hash, Instant now) {
        if (asked < limit) {
            return;
        }
        tally(what);
        var oldest = jdbc.sql("select min(asked_at) from identity.phone_code_requests where " + column
                        + " = :hash and asked_at > :since")
                .param("hash", hash)
                .param("since", Timestamp.from(now.minus(Duration.ofHours(1))))
                .query(Timestamp.class)
                .single();
        var retry = oldest == null
                ? Duration.ofHours(1)
                : Duration.between(now, oldest.toInstant().plus(Duration.ofHours(1)));
        throw ApiProblem.of(
                        Problem.RATE_LIMITED,
                        "Too many codes were asked for. Wait, then try again, or use Google or email.")
                .retryAfter(retry.isNegative() ? Duration.ofSeconds(1) : retry);
    }

    private long count(
            Instant since,
            @org.jspecify.annotations.Nullable String column,
            byte @org.jspecify.annotations.Nullable [] hash) {
        var sql = "select count(*) from identity.phone_code_requests where asked_at >= :since"
                + (column == null ? "" : " and " + column + " = :hash");
        var statement = jdbc.sql(sql).param("since", Timestamp.from(since));
        if (column != null) {
            statement = statement.param("hash", hash);
        }
        return statement.query(Long.class).single();
    }

    private void tally(String reason) {
        refused.computeIfAbsent(
                        reason,
                        why -> Counter.builder("identity.phone_codes.refused")
                                .description(
                                        "SMS sign-in codes refused before the provider was asked, by why (ADR 0068)")
                                .tag("reason", why)
                                .register(registry))
                .increment();
    }
}
