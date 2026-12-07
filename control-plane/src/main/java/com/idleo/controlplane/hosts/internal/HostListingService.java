package com.idleo.controlplane.hosts.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.hosts.HostListings;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Listings: the batch price and the host's limits (ADR 0015). */
@Service
class HostListingService implements HostListings {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountProfiles profiles;

    HostListingService(JdbcClient jdbc, Clock clock, AccountProfiles profiles) {
        this.profiles = profiles;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Optional<Listing> listing(UUID hostId) {
        return jdbc.sql("""
                        select l.price_paise_per_min, l.price_per_hour, l.currency, h.gpu_temp_cap_c, h.keep_free_gb
                        from hosts.hosts h
                        join hosts.price_listings l on l.host_id = h.id and l.workload_type = 'batch'
                        where h.id = :hostId
                        """)
                .param("hostId", hostId)
                .query((rs, n) -> new Listing(
                        rs.getInt("price_paise_per_min"),
                        rs.getInt("gpu_temp_cap_c"),
                        rs.getInt("keep_free_gb"),
                        rs.getLong("price_per_hour"),
                        rs.getString("currency")))
                .optional();
    }

    /**
     * Sets the owner's listing, replacing any earlier one, and returns it as stored; empty if the host isn't theirs or
     * was removed. A {@code keepFreeGb} left out keeps the host's stored value: a request that doesn't mention the
     * owner's disk never changes it.
     *
     * <p>The price is in the owner's currency, and the host is in the owner's country (ADR 0066): the scheduler reads both
     * from here.
     */
    @Transactional
    Optional<Listing> put(
            UUID ownerUserId, UUID hostId, HourlyPrice price, int gpuTempCapC, @Nullable Integer keepFreeGb) {
        var owner = profiles.of(ownerUserId);
        if (!price.currency().equals(owner.currency())) {
            throw new IllegalArgumentException("a listing is priced in its owner's currency");
        }
        var now = Timestamp.from(Instant.now(clock));
        int updated = jdbc.sql("""
                        update hosts.hosts
                        set gpu_temp_cap_c = :cap, keep_free_gb = coalesce(:keepFree, keep_free_gb), country = :country,
                            updated_at = :now
                        where id = :hostId and owner_user_id = :owner and status <> 'removed'
                        """)
                .param("cap", gpuTempCapC)
                .param("keepFree", keepFreeGb, java.sql.Types.INTEGER)
                .param("country", owner.country())
                .param("now", now)
                .param("hostId", hostId)
                .param("owner", ownerUserId)
                .update();
        if (updated == 0) {
            return Optional.empty();
        }
        jdbc.sql("""
                        insert into hosts.price_listings
                            (host_id, workload_type, price_paise_per_min, price_per_hour, currency, created_at, updated_at)
                        values (:hostId, 'batch', :perMinute, :perHour, :currency, :now, :now)
                        on conflict (host_id, workload_type)
                        do update set price_paise_per_min = excluded.price_paise_per_min,
                                      price_per_hour = excluded.price_per_hour, currency = excluded.currency,
                                      updated_at = excluded.updated_at
                        """)
                .param("hostId", hostId)
                .param("perMinute", price.perMinuteRoundedUp())
                .param("perHour", price.perHour().minorUnits())
                .param("currency", price.perHour().currencyCode())
                .param("now", now)
                .update();
        return listing(hostId);
    }

    /**
     * The price an owner asked for: {@code perHour} in minor units of their currency, or, as the first API has it, {@code
     * paisePerMinute}, for an owner paid in INR. Exactly one of the two.
     */
    HourlyPrice priceAsked(UUID ownerUserId, @Nullable Long perHour, @Nullable Integer paisePerMinute) {
        if ((perHour == null) == (paisePerMinute == null)) {
            throw ApiProblem.invalid("pricePerHour", "give the price an hour, or the price a minute, and not both.");
        }
        var owner = profiles.of(ownerUserId);
        if (perHour != null) {
            return new HourlyPrice(owner.money(perHour));
        }
        if (!owner.currency().equals(Paise.INR)) {
            throw ApiProblem.invalid(
                    "batchPricePaisePerMin", "a price in paise is for an owner paid in INR; give pricePerHour.");
        }
        return HourlyPrice.ofPaisePerMinute(paisePerMinute);
    }
}
