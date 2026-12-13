package com.idleo.controlplane.billing;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * When a host's weekly payout is (ADR 0040, ADR 0066): {@code payouts.weekly-cron}, Monday at 10:00, where the host is. The payouts
 * module pays on it, and what a host is told of it comes from here too.
 */
@Component
public class Paydays {

    private final CronExpression weekly;

    Paydays(@Value("${payouts.weekly-cron}") String weekly) {
        this.weekly = CronExpression.parse(weekly);
    }

    /** The first one after {@code now}. */
    public Instant next(Instant now, ZoneId zone) {
        return Objects.requireNonNull(weekly.next(now.atZone(zone))).toInstant();
    }

    /** The last one that has come, {@code now} included. */
    public Instant last(Instant now, ZoneId zone) {
        var last = next(now.minus(Duration.ofDays(8)), zone);
        for (var each = last; !each.isAfter(now); each = next(each, zone)) {
            last = each;
        }
        return last;
    }
}
