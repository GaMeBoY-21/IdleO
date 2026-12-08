package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.Countries;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.identity.Side;
import com.idleo.controlplane.notifications.AccountEmails;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * People waiting for a country to open (ADR 0066): an email address, used for one email and nothing else. It's deleted once
 * that's sent, or when its owner takes it back with the token they were given.
 */
@Component
class Waitlist {

    private static final Logger log = LoggerFactory.getLogger(Waitlist.class);

    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final Clock clock;
    private final AccountEmails emails;
    private final OneAtATime oneAtATime;
    private final SecureRandom random = new SecureRandom();

    private final Markets markets;

    Waitlist(
            JdbcClient jdbc,
            IdGenerator ids,
            Clock clock,
            AccountEmails emails,
            OneAtATime oneAtATime,
            Markets markets) {
        this.markets = markets;
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
        this.emails = emails;
        this.oneAtATime = oneAtATime;
    }

    /** Keeps the address; the same one again for the country changes nothing. Returns the token that takes it back. */
    String join(String country, Side side, String email) {
        var bytes = new byte[24];
        random.nextBytes(bytes);
        var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.sql("""
                        insert into markets.waitlist (id, country, side, email, token_hash, created_at)
                        values (:id, :country, :side, :email, :hash, :now)
                        on conflict (country, side, email) do nothing
                        """)
                .param("id", ids.newId())
                .param("country", country)
                .param("side", side.code())
                .param("email", email.strip().toLowerCase(Locale.ROOT))
                .param("hash", hash(token))
                .param("now", Timestamp.from(Instant.now(clock).truncatedTo(ChronoUnit.MICROS)))
                .update();
        return token;
    }

    /** Takes an address back; a token we don't have does nothing, and says nothing either. */
    void leave(String token) {
        jdbc.sql("delete from markets.waitlist where token_hash = :hash")
                .param("hash", hash(token))
                .update();
    }

    long waiting(String country, Side side) {
        return jdbc.sql("select count(*) from markets.waitlist where country = :country and side = :side")
                .param("country", country)
                .param("side", side.code())
                .query(Long.class)
                .single();
    }

    /** Tells everyone whose country has opened, and forgets them. One whose email is refused is tried again next time. */
    @Scheduled(fixedDelayString = "${markets.waitlist.tell-every}")
    void tell() {
        oneAtATime.run("markets:waitlist", () -> {
            record Waiting(UUID id, String country, String side, String email) {}
            var told = jdbc.sql("""
                            select w.id, w.country, w.side, w.email from markets.waitlist w
                            join markets.markets m on m.country = w.country
                            where case w.side when 'renting' then m.renting else m.hosting end
                            order by w.created_at limit 200
                            """)
                    .query((rs, n) -> new Waiting(
                            rs.getObject("id", UUID.class),
                            rs.getString("country"),
                            rs.getString("side"),
                            rs.getString("email")))
                    .list();
            for (var one : told) {
                var market = markets.of(one.country());
                var country = Countries.name(one.country(), market.language());
                try {
                    emails.sendOnce(
                            one.email(),
                            new AccountProfile(
                                    one.country(), market.currency(), market.language(), AccountProfile.INDIA.zone()),
                            one.id(),
                            "IdleO is open in " + country,
                            one.side().equals(Side.RENTING.code())
                                    ? "You asked us to tell you when you can rent a GPU in " + country
                                            + ". You can now. We've deleted your address from this list."
                                    : "You asked us to tell you when you can earn from your laptop in " + country
                                            + ". You can now. We've deleted your address from this list.",
                            "/");
                } catch (RuntimeException refused) {
                    log.warn("Someone waiting for {} couldn't be told; trying again later", one.country());
                    continue;
                }
                jdbc.sql("delete from markets.waitlist where id = :id")
                        .param("id", one.id())
                        .update();
            }
        });
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
