package com.idleo.controlplane.billing;

import com.idleo.controlplane.HourlyPrice;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What a host earned, read from the ledger's {@code host_payable} entries and nowhere else, so it always matches the
 * ledger (ADR 0023). Sessions asks for its host-facing views, and the agent gateway for the tray's today.
 */
public interface HostEarnings {

    /**
     * What one session paid a host.
     *
     * @param creditedPaise the host's share of what was charged
     * @param givenBackPaise what was taken back for lost time
     */
    record Earned(long creditedPaise, long givenBackPaise) {

        public static final Earned NONE = new Earned(0, 0);

        public long netPaise() {
            return creditedPaise - givenBackPaise;
        }
    }

    /** What each of these sessions paid the host; a session that paid it nothing yet isn't in the map. */
    Map<UUID, Earned> bySession(UUID hostId, Collection<UUID> sessionIds);

    /**
     * What one session was to the renter and to us, on this host: {@code chargedPaise - feePaise -
     * refundedAfterPaise} is what the session earned the host.
     *
     * @param chargedPaise charged before tax for this host's minutes, less what was given back for lost time
     * @param feePaise our part of that
     * @param refundedAfterPaise taken back from the host since, for a refund after a report
     */
    record Split(long chargedPaise, long feePaise, long refundedAfterPaise) {}

    /**
     * The split of each of these sessions on the host; one that charged nothing yet, or in another currency than the
     * host's, isn't in the map.
     */
    Map<UUID, Split> splits(UUID hostId, Collection<UUID> sessionIds);

    /** What the host earns in, and so what every amount here is in: its owner's currency (ADR 0066). */
    String currencyOf(UUID hostId);

    /**
     * The host's share, in its own currency, of an amount charged but not settled yet, split the way a settlement splits it.
     *
     * @param charged in minor units of the renter's currency, at {@code price}, which is {@code hostPrice} to the host
     */
    long shareOf(long charged, HourlyPrice price, HourlyPrice hostPrice);

    /** What the host has earned today, this week from Monday and this month, less what was given back. */
    record Lately(long today, long week, long month) {}

    /** In its owner's calendar (ADR 0066), from the same entries as their Earnings, for the host's tray (ADR 0034). */
    Lately earnedLately(UUID hostId);

    /**
     * A payout that took the host's earnings: when it was made up and how much of the host's earnings it took, before any
     * deductions.
     */
    record Payout(Instant sentAt, long amountPaise) {}

    /** The latest payout that took the host's earnings, if any has. */
    Optional<Payout> lastPayout(UUID hostId);

    /** The date of its owner's next weekly payout, where they are, while payouts are running; none while they aren't. */
    Optional<LocalDate> nextPayoutOn(UUID hostId);
}
