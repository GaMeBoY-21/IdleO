package com.idleo.controlplane.billing;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What the ledger's host entries don't say: which service a settlement or a refund was for, and for how many minutes
 * (ADR 0023). Billing declares this port and the metering module implements it, because metering already depends on
 * billing and sessions, and billing can't depend on either. The amounts always come from the ledger; this only labels
 * them.
 */
public interface EarningDetails {

    /** A ledger transaction's entry for one host. */
    record Key(UUID txnId, UUID hostId) {}

    /**
     * @param serviceName the service the session ran; null if it isn't in the catalog any more
     * @param minutes the minutes the host was paid for, or, for a refund, the minutes given back
     */
    record Detail(@Nullable String serviceName, int minutes) {}

    /** The detail of each of these settlement and refund transactions; one without any isn't in the map. */
    Map<Key, Detail> of(Collection<Key> keys);

    /**
     * What the renter of each of these sessions was charged, before tax, for the minutes on this host, less what was
     * given back to them for lost time. A session charged in another currency than the host's isn't in the map.
     */
    Map<UUID, Long> charged(UUID hostId, Collection<UUID> sessionIds);

    /** The minutes these hosts were paid for since each moment, and in all, less the minutes given back. */
    record Minutes(long today, long week, long month, long all) {}

    Minutes minutes(Collection<UUID> hostIds, Instant today, Instant week, Instant month);

    /**
     * What these hosts drew for the minutes of work they reported, charged or not: {@code gpuWattMinutes} of the
     * {@code minutes} that said their power, and {@code unmeasured} minutes that didn't.
     */
    record Drawn(long gpuWattMinutes, long minutes, long unmeasured) {

        public static final Drawn NOTHING = new Drawn(0, 0, 0);

        public Drawn plus(Drawn other) {
            return new Drawn(
                    gpuWattMinutes + other.gpuWattMinutes, minutes + other.minutes, unmeasured + other.unmeasured);
        }
    }

    record DrawnLately(Drawn today, Drawn week, Drawn month) {}

    DrawnLately drawn(Collection<UUID> hostIds, Instant today, Instant week, Instant month);

    /** The same for the minutes each of these settlements charged; one that charged none isn't in the map. */
    Map<Key, Drawn> drawnBySettlement(Collection<Key> keys);

    /**
     * @param minutes minutes on these hosts that were charged and not given back
     * @param avgGpuPct the GPU's average use in them, as the laptop reported it; null where no minute said
     */
    record Busy(long minutes, @Nullable Integer avgGpuPct) {}

    /** Each day of {@code zone} from {@code from} that had any such minute. */
    Map<LocalDate, Busy> busy(Collection<UUID> hostIds, Instant from, ZoneId zone);
}
