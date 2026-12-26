package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.ControlRoom;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.Sealer;
import com.idleo.controlplane.identity.SignInCodeEmails;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Signing in with a code sent by email (ADR 0084). The provider still does the signing in: it makes a sign-in link without
 * sending it, we email a 6-digit code of our own, and the right code gives the browser the link's own code, once, to finish
 * with. So whoever finishes has opened that email, and any password a stranger had set on the address is gone.
 *
 * <ul>
 *   <li><b>Asking</b> ({@link #ask}): not again for the same email within {@code
 *       identity.email-codes.again-after} (30 seconds), and not over {@code
 *       limits.email-codes-per-email-per-hour}, {@code -per-device-per-hour} or {@code -per-address-per-hour}: 429 {@code
 *       rate-limited}; not over {@code limits.email-codes-per-day} in all, since midnight UTC: 503 {@code
 *       email-codes-paused}, as the email provider's free plan is shared with notices. A new code ends the last one. The
 *       answer never depends on whether the email has an account: nothing here looks one up.
 *   <li><b>Confirming</b> ({@link #confirm}): ten minutes, five tries, once.
 *   <li><b>What's kept</b>: the code's keyed hash, and the link's code with its address sealed, both deleted when the code is
 *       used, replaced or over; then only keyed hashes, two days. Neither code is ever logged.
 *   <li><b>The proof</b> ({@link #proved}): our own record that this email was opened for this sign-in. The provider's name for
 *       a sign-in is no proof, being one name for a link and a password.
 * </ul>
 *
 * Counted in PostgreSQL under one advisory lock, as SMS codes are ({@link PhoneCodes}).
 */
@Service
@EnableConfigurationProperties(RequestLimitsProperties.class)
class EmailCodes implements ControlRoom.HealthSource {

    static final Duration LIFE = Duration.ofMinutes(10);
    static final int TRIES = 5;

    /**
     * How long after its code was confirmed a sign-in may say it happened and still be that code's: the browser finishes at
     * once. The minute before is for the provider's clock, and its whole seconds.
     */
    private static final Duration FINISHED_WITHIN = Duration.ofMinutes(2);

    private static final Duration CLOCKS_APART = Duration.ofMinutes(1);
    private static final Logger log = LoggerFactory.getLogger(EmailCodes.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final RequestLimitsProperties limits;
    private final CodeHashes hashes;
    private final ProviderAccounts provider;
    private final SignInCodeEmails emails;
    private final SecureRandom random = new SecureRandom();
    private final Sealer sealer;
    private final Map<String, Counter> refused;
    private final Counter runningLow;
    private final Duration againAfter;

    EmailCodes(
            JdbcClient jdbc,
            TransactionTemplate transactions,
            IdGenerator ids,
            Clock clock,
            RequestLimitsProperties limits,
            CodeHashes hashes,
            ProviderAccounts provider,
            SignInCodeEmails emails,
            MeterRegistry registry,
            @Value("${identity.email-codes.again-after}") Duration againAfter) {
        this.againAfter = againAfter;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
        this.limits = limits;
        this.hashes = hashes;
        this.provider = provider;
        this.emails = emails;
        // A key of its own, made from the codes' key, so there's no second secret to keep.
        this.sealer = new Sealer(
                Base64.getEncoder().encodeToString(hashes.hashAsIs(CodeHashes.Kind.EMAIL_LINK_KEY, "")),
                "identity.invite-code-key",
                random);
        // Made now, not at the first refusal: an alert can't see a counter's first step up from nothing.
        this.refused = Stream.of("cap", "soon", "email", "device", "address", "not_sent")
                .collect(Collectors.toMap(
                        Function.identity(),
                        why -> Counter.builder("identity.email_codes.refused")
                                .description("Sign-in codes by email not sent, by why (ADR 0084)")
                                .tag("reason", why)
                                .register(registry)));
        this.runningLow = Counter.builder("identity.email_codes.running_low")
                .description("Days on which four fifths of the day's sign-in codes by email were used (ADR 0084)")
                .register(registry);
    }

    /** @param again when the next code may be asked for */
    record Asked(UUID id, Instant expiresAt, Instant again) {}

    /** Sends a code to {@code email}, or throws why not. Never in a transaction: it calls the provider and the mail server. */
    Asked ask(String email, String device, String address) {
        var to = normalised(email);
        var id = ids.newId();
        var asked = Objects.requireNonNull(transactions.execute(status -> reserve(id, to, device, address)));
        var code = "%06d".formatted(random.nextInt(1_000_000));
        try {
            var link = provider.emailLinkCode(to);
            keep(id, code, link + "\n" + to);
            emails.send(to, code, id, LIFE.toMinutes());
        } catch (ProviderAccounts.AddressRefused notAnAddress) {
            forget(id);
            throw ApiProblem.invalid("email", "isn't an address we can send to. Check it and try again.");
        } catch (RuntimeException e) {
            forget(id);
            tally("not_sent");
            log.warn("A sign-in code couldn't be sent", e);
            throw ApiProblem.of(
                            Problem.EMAIL_CODE_NOT_SENT,
                            "We couldn't send a code just now. Try again in a moment, or sign in another way.")
                    .retryAfter(againAfter);
        }
        return asked;
    }

    /** Takes a place under every limit, and ends the email's last code. */
    private Asked reserve(UUID id, String email, String device, String address) {
        // One ask at a time decides, so two can't both take the day's last place.
        jdbc.sql("select pg_advisory_xact_lock(hashtext('identity.email-codes'))")
                .query((rs, n) -> 1)
                .list();
        var now = Instant.now(clock);
        var emailHash = hashes.hashAsIs(CodeHashes.Kind.EMAIL, email);
        var deviceHash = hashes.hashAsIs(CodeHashes.Kind.DEVICE, device);
        var addressHash = hashes.hashAsIs(CodeHashes.Kind.ADDRESS, address);
        var again = jdbc.sql("""
                        select asked_at from identity.email_codes where email_hash = :hash and asked_at > :since
                        order by asked_at desc limit 1
                        """)
                .param("hash", emailHash)
                .param("since", Timestamp.from(now.minus(againAfter)))
                .query(Timestamp.class)
                .optional()
                .map(last -> last.toInstant().plus(againAfter));
        if (again.isPresent()) {
            tally("soon");
            throw ApiProblem.of(
                            Problem.RATE_LIMITED,
                            "A code was sent to this email a moment ago. Wait, then ask for another.")
                    .retryAfter(Duration.between(now, again.get()));
        }
        limit("email", "email_hash", emailHash, limits.emailCodesPerEmailPerHour(), now);
        limit("device", "device_hash", deviceHash, limits.emailCodesPerDevicePerHour(), now);
        limit("address", "address_hash", addressHash, limits.emailCodesPerAddressPerHour(), now);
        long today = today(now);
        if (today >= limits.emailCodesPerDay()) {
            tally("cap");
            throw ApiProblem.of(
                            Problem.EMAIL_CODES_PAUSED,
                            "We can't send more codes by email today. Sign in with your password or Google for now.")
                    .retryAfter(Duration.between(now, midnight(now).plus(Duration.ofDays(1))));
        }
        if (today + 1 == low()) {
            runningLow.increment();
        }
        jdbc.sql("""
                        update identity.email_codes set code_hash = null, link_sealed = null
                        where email_hash = :hash and code_hash is not null
                        """).param("hash", emailHash).update();
        var expires = now.plus(LIFE);
        jdbc.sql("""
                        insert into identity.email_codes
                            (id, asked_at, expires_at, email_hash, device_hash, address_hash)
                        values (:id, :at, :expires, :email, :device, :address)
                        """)
                .param("id", id)
                .param("at", Timestamp.from(now))
                .param("expires", Timestamp.from(expires))
                .param("email", emailHash)
                .param("device", deviceHash)
                .param("address", addressHash)
                .update();
        return new Asked(id, expires, now.plus(againAfter));
    }

    /** Over a limit: 429, retrying when the oldest of the hour's asks is an hour old. */
    private void limit(String what, String column, byte[] hash, int limit, Instant now) {
        var hourAgo = now.minus(Duration.ofHours(1));
        record Hour(long asked, @Nullable Instant oldest) {}
        var hour = jdbc.sql("select count(*), min(asked_at) from identity.email_codes where " + column
                        + " = :hash and asked_at > :since")
                .param("hash", hash)
                .param("since", Timestamp.from(hourAgo))
                .query((rs, n) -> new Hour(
                        rs.getLong(1),
                        rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant()))
                .single();
        if (hour.asked() < limit) {
            return;
        }
        tally(what);
        var retry = hour.oldest() == null ? Duration.ofHours(1) : Duration.between(hourAgo, hour.oldest());
        throw ApiProblem.of(
                        Problem.RATE_LIMITED,
                        "Too many codes were asked for. Wait, then try again, or sign in another way.")
                .retryAfter(retry.compareTo(Duration.ofSeconds(1)) < 0 ? Duration.ofSeconds(1) : retry);
    }

    private long today(Instant now) {
        return jdbc.sql("select count(*) from identity.email_codes where asked_at >= :since")
                .param("since", Timestamp.from(midnight(now)))
                .query(Long.class)
                .single();
    }

    private static Instant midnight(Instant now) {
        return now.atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.DAYS).toInstant();
    }

    /** The code that makes four fifths of the day's. */
    private long low() {
        return Math.ceilDiv(limits.emailCodesPerDay() * 4L, 5L);
    }

    private void keep(UUID id, String code, String link) {
        jdbc.sql("update identity.email_codes set code_hash = :code, link_sealed = :link where id = :id")
                .param("code", hash(id, code))
                .param("link", sealer.seal(id.toString(), link))
                .param("id", id)
                .update();
    }

    private byte[] hash(UUID id, String code) {
        return hashes.hashAsIs(CodeHashes.Kind.EMAIL_CODE, id + ":" + code);
    }

    private void forget(UUID id) {
        jdbc.sql("update identity.email_codes set code_hash = null, link_sealed = null where id = :id")
                .param("id", id)
                .update();
    }

    private sealed interface Outcome {
        record Right(String link, String email) implements Outcome {}

        record Wrong(int triesLeft) implements Outcome {}

        record Ended() implements Outcome {}
    }

    /**
     * The link's own code, once, for the right code. 400 {@code email-code-wrong} says how many tries are left; 410 {@code
     * email-code-ended} for one used, replaced, expired, out of tries, or never sent.
     */
    String confirm(UUID id, String code) {
        // A wrong try is kept, so the refusal is thrown after this commits.
        var outcome = Objects.requireNonNull(transactions.execute(status -> tryCode(id, code)));
        return switch (outcome) {
            case Outcome.Right right -> {
                try {
                    // Whoever made an account for this address without proving it gives it up before its owner signs
                    // in.
                    provider.releaseUnproved(right.email());
                } catch (RuntimeException e) {
                    log.warn("A confirmed sign-in code couldn't be finished at the provider", e);
                    throw ApiProblem.of(
                                    Problem.EMAIL_CODE_NOT_SENT,
                                    "We couldn't reach the sign-in service. Ask for a new code and try again.")
                            .retryAfter(againAfter);
                }
                yield right.link();
            }
            case Outcome.Wrong wrong ->
                throw ApiProblem.of(
                        Problem.EMAIL_CODE_WRONG,
                        wrong.triesLeft() == 1
                                ? "That code isn't right. One try is left."
                                : "That code isn't right. " + wrong.triesLeft() + " tries are left.");
            case Outcome.Ended ended ->
                throw ApiProblem.of(Problem.EMAIL_CODE_ENDED, "That code doesn't work any more. Send a new one.");
        };
    }

    private record Live(byte[] code, byte[] link, int tries, Instant expiresAt) {}

    private Outcome tryCode(UUID id, String code) {
        var found = jdbc.sql("""
                        select code_hash, link_sealed, tries, expires_at from identity.email_codes
                        where id = :id and code_hash is not null for update
                        """)
                .param("id", id)
                .query((rs, n) -> new Live(
                        rs.getBytes("code_hash"),
                        rs.getBytes("link_sealed"),
                        rs.getInt("tries"),
                        rs.getTimestamp("expires_at").toInstant()))
                .optional();
        if (found.isEmpty()) {
            return new Outcome.Ended();
        }
        var live = found.get();
        var now = Instant.now(clock);
        if (!now.isBefore(live.expiresAt())) {
            forget(id);
            return new Outcome.Ended();
        }
        if (!MessageDigest.isEqual(live.code(), hash(id, code))) {
            int tries = live.tries() + 1;
            jdbc.sql("update identity.email_codes set tries = :tries where id = :id")
                    .param("tries", tries)
                    .param("id", id)
                    .update();
            if (tries >= TRIES) {
                forget(id);
                return new Outcome.Ended();
            }
            return new Outcome.Wrong(TRIES - tries);
        }
        jdbc.sql("""
                        update identity.email_codes set confirmed_at = :now, code_hash = null, link_sealed = null
                        where id = :id
                        """).param("now", Timestamp.from(now)).param("id", id).update();
        var link = sealer.open(id.toString(), live.link()).split("\n", 2);
        return new Outcome.Right(link[0], link[1]);
    }

    /**
     * Whether the sign-in at {@code signedInAt} (a token's {@code auth_time}) was by a code we sent to {@code email}, confirmed
     * after {@code since}. The only thing that says an email was opened: never the provider's name for the sign-in.
     */
    boolean proved(String email, Instant signedInAt, Instant since) {
        return jdbc.sql("""
                        select exists (select 1 from identity.email_codes
                                       where email_hash = :email and confirmed_at > :since
                                         and confirmed_at between :from and :to)
                        """)
                .param("email", hashes.hashAsIs(CodeHashes.Kind.EMAIL, normalised(email)))
                .param("since", Timestamp.from(since))
                .param("from", Timestamp.from(signedInAt.minus(FINISHED_WITHIN)))
                .param("to", Timestamp.from(signedInAt.plus(CLOCKS_APART)))
                .query(Boolean.class)
                .single();
    }

    /** Deletes what's left of codes that ran out unused: their hashes, and the links' codes. */
    @Scheduled(fixedDelayString = "${identity.email-codes.forget-every}")
    void forgetExpired() {
        jdbc.sql("""
                        update identity.email_codes set code_hash = null, link_sealed = null
                        where code_hash is not null and expires_at <= :now
                        """).param("now", Timestamp.from(Instant.now(clock))).update();
    }

    @Override
    public List<ControlRoom.Check> checks(Instant now) {
        long sent = today(now);
        return List.of(new ControlRoom.Check(
                "sign-in codes by email",
                sent < low(),
                sent + " of the day's " + limits.emailCodesPerDay() + " codes asked for"));
    }

    private static String normalised(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private void tally(String reason) {
        Objects.requireNonNull(refused.get(reason)).increment();
    }
}
