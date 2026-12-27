package com.idleo.controlplane.scheduling.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.Flag;
import com.idleo.controlplane.Flags;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.scheduling.GpuFree;
import com.idleo.controlplane.sessions.RenterTerms;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * "Tell me when one is free" (ADR 0087): one wish a person, for a GPU with this much memory at this price or less. The first
 * laptop that fits and is free ends it, in the transaction that announces it, so nobody is told twice. Nothing is held.
 */
@Component
class GpuWaits {

    private static final Logger log = LoggerFactory.getLogger(GpuWaits.class);
    private static final int LOOKED_AT_ONCE = 500;

    record Waiting(UUID userId, int gpuMemoryMb, @Nullable HourlyPrice maxPrice, String currency, Instant askedAt) {}

    private final JdbcClient jdbc;
    private final GpuList list;
    private final AccountProfiles profiles;
    private final ExchangeRates rates;
    private final Flags flags;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final OneAtATime oneAtATime;
    private final Clock clock;

    GpuWaits(
            JdbcClient jdbc,
            GpuList list,
            AccountProfiles profiles,
            ExchangeRates rates,
            Flags flags,
            ApplicationEventPublisher events,
            PlatformTransactionManager transactionManager,
            OneAtATime oneAtATime,
            Clock clock) {
        this.jdbc = jdbc;
        this.list = list;
        this.profiles = profiles;
        this.rates = rates;
        this.flags = flags;
        this.events = events;
        this.transactions = new TransactionTemplate(transactionManager);
        this.oneAtATime = oneAtATime;
        this.clock = clock;
    }

    Optional<Waiting> of(UUID userId) {
        return jdbc.sql("select * from scheduling.gpu_waits where user_id = :user")
                .param("user", userId)
                .query(GpuWaits::read)
                .optional();
    }

    private static Waiting read(ResultSet rs, int row) throws SQLException {
        long max = rs.getLong("max_price_per_hour");
        var currency = rs.getString("currency");
        return new Waiting(
                rs.getObject("user_id", UUID.class),
                rs.getInt("vram_mb"),
                rs.wasNull() || max == 0 ? null : HourlyPrice.of(max, currency),
                currency,
                rs.getTimestamp("asked_at").toInstant());
    }

    /** Waits for this from now on, in place of anything they waited for before. */
    void ask(UUID userId, int gpuMemoryMb, @Nullable Long maxPricePerHour) {
        jdbc.sql("""
                        insert into scheduling.gpu_waits (user_id, vram_mb, max_price_per_hour, currency, asked_at)
                        values (:user, :vram, :max, :currency, :now)
                        on conflict (user_id) do update
                        set vram_mb = excluded.vram_mb, max_price_per_hour = excluded.max_price_per_hour,
                            currency = excluded.currency, asked_at = excluded.asked_at
                        """)
                .param("user", userId)
                .param("vram", gpuMemoryMb)
                .param("max", maxPricePerHour)
                .param("currency", profiles.of(userId).currencyCode())
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
    }

    void forget(UUID userId) {
        jdbc.sql("delete from scheduling.gpu_waits where user_id = :user")
                .param("user", userId)
                .update();
    }

    @Scheduled(fixedDelayString = "${scheduling.gpu-waits-every}", initialDelayString = "${scheduling.gpu-waits-every}")
    void look() {
        if (flags.paused(Flag.BOOKINGS_NEW) || flags.paused(Flag.SESSIONS_START)) {
            // Nobody is told to come and rent what can't be rented.
            return;
        }
        try {
            oneAtATime.run("scheduling:gpu-waits", this::lookNow);
        } catch (RuntimeException e) {
            log.warn("Looking for GPUs people wait for failed; it runs again shortly", e);
        }
    }

    void lookNow() {
        var waiting = jdbc.sql("select * from scheduling.gpu_waits order by asked_at limit :most")
                .param("most", LOOKED_AT_ONCE)
                .query(GpuWaits::read)
                .list();
        for (var wait : waiting) {
            list.seenBy(wait.userId(), RenterTerms.browsing(profiles.of(wait.userId()), rates)).gpus().stream()
                    .filter(GpuList.Listed::free)
                    .filter(gpu -> gpu.gpu().gpuMemoryMb() >= wait.gpuMemoryMb())
                    .filter(gpu -> gpu.gpu().currency().equals(wait.currency())
                            && (wait.maxPrice() == null || gpu.price().compareTo(wait.maxPrice()) <= 0))
                    .min(Comparator.comparing(GpuList.Listed::price))
                    .ifPresent(gpu -> tell(wait, gpu));
        }
    }

    private void tell(Waiting wait, GpuList.Listed gpu) {
        transactions.executeWithoutResult(status -> {
            int ended = jdbc.sql("delete from scheduling.gpu_waits where user_id = :user and asked_at = :asked")
                    .param("user", wait.userId())
                    .param("asked", Timestamp.from(wait.askedAt()))
                    .update();
            if (ended == 1) {
                events.publishEvent(new GpuFree(
                        wait.userId(),
                        gpu.gpu().id(),
                        gpu.gpu().model(),
                        gpu.gpu().gpuMemoryMb(),
                        gpu.price(),
                        wait.askedAt()));
            }
        });
    }
}
