package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.JobAges;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.billing.WeekEarned;
import com.idleo.controlplane.hosts.HostOwners;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Set;
import java.util.TreeMap;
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
 * Tells each owner what their machines earned last week (ADR 0026), from Monday 9 am where they are, their own Monday to Sunday
 * (ADR 0066): {@link WeekEarned}, for notifications to deliver. The figure is the ledger's, the one Earnings shows. An owner who earned nothing isn't told.
 *
 * <p>A time zone at a time, a few owners a turn, in order of their id, so a large fleet's emails go out over minutes. How far it got is kept
 * with the events it published, in one transaction, so a restart carries on and nobody is told twice; a week missed
 * because nothing ran is told late, until the next one ends.
 */
@Component
class WeeklyEarnings {

    static final String TASK = "weekly-earnings";
    static final LocalTime FROM = LocalTime.of(9, 0);
    static final int BATCH = 100;

    private static final Logger log = LoggerFactory.getLogger(WeeklyEarnings.class);

    private final JdbcClient jdbc;
    private final HostOwners owners;
    private final AccountProfiles profiles;
    private final ApplicationEventPublisher events;
    private final OneAtATime oneAtATime;
    private final JobAges ages;
    private final TransactionTemplate transactions;
    private final Clock clock;

    WeeklyEarnings(
            JdbcClient jdbc,
            HostOwners owners,
            AccountProfiles profiles,
            ApplicationEventPublisher events,
            OneAtATime oneAtATime,
            JobAges ages,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.jdbc = jdbc;
        this.owners = owners;
        this.profiles = profiles;
        this.events = events;
        this.oneAtATime = oneAtATime;
        this.ages = ages;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
        ages.register(TASK);
    }

    @Scheduled(
            fixedDelayString = "${billing.weekly-earnings.every}",
            initialDelayString = "${billing.weekly-earnings.every}")
    void tell() {
        try {
            oneAtATime.run(TASK, () -> {
                tellSome();
                ages.succeeded(TASK);
            });
        } catch (RuntimeException e) {
            log.warn("Telling owners what last week earned failed; it carries on at the next turn", e);
        }
    }

    /** The Monday of the last week to have ended, once it's 9 am on the Monday after; before that, the one before. */
    static LocalDate lastWeek(Instant now, ZoneId zone) {
        var there = now.atZone(zone).minus(java.time.Duration.ofSeconds(FROM.toSecondOfDay()));
        return there.toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .minusWeeks(1);
    }

    private record Progress(@Nullable UUID lastOwner, boolean done) {}

    private record Earned(long netPaise, int machines) {}

    /** Publishes the next owners' events, at most {@link #BATCH} of each time zone: how many. */
    int tellSome() {
        int told = 0;
        for (var zone : profiles.zones()) {
            told += tellSome(zone);
        }
        return told;
    }

    private int tellSome(ZoneId zone) {
        var week = lastWeek(Instant.now(clock), zone);
        if (jdbc.sql("""
                        select exists (select 1 from billing.earnings_zone_weeks
                                       where zone = :zone and week_start = :week and done_at is not null)
                        """)
                .param("zone", zone.getId())
                .param("week", week)
                .query(Boolean.class)
                .single()) {
            return 0;
        }
        var told = transactions.execute(status -> {
            jdbc.sql(
                            "insert into billing.earnings_zone_weeks (zone, week_start) values (:zone, :week) on conflict do nothing")
                    .param("zone", zone.getId())
                    .param("week", week)
                    .update();
            var progress = jdbc.sql("""
                            select last_owner, done_at is not null as done from billing.earnings_zone_weeks
                            where zone = :zone and week_start = :week for update
                            """)
                    .param("zone", zone.getId())
                    .param("week", week)
                    .query((rs, n) -> new Progress(rs.getObject("last_owner", UUID.class), rs.getBoolean("done")))
                    .single();
            if (progress.done()) {
                return 0;
            }
            // Compared as text, so the order is the same here and in the next turn.
            var after = progress.lastOwner() == null ? "" : progress.lastOwner().toString();
            var rest = earnedBy(week, zone).tailMap(after, false);
            UUID last = progress.lastOwner();
            int published = 0;
            for (var entry : rest.entrySet()) {
                if (published == BATCH) {
                    break;
                }
                last = UUID.fromString(entry.getKey());
                events.publishEvent(new WeekEarned(
                        last,
                        week,
                        entry.getValue().netPaise(),
                        entry.getValue().machines()));
                published++;
            }
            jdbc.sql("""
                            update billing.earnings_zone_weeks
                            set last_owner = :last, told = told + :published, done_at = :done
                            where zone = :zone and week_start = :week
                            """)
                    .param("zone", zone.getId())
                    .param("last", last)
                    .param("published", published)
                    .param("done", published == rest.size() ? Timestamp.from(Instant.now(clock)) : null)
                    .param("week", week)
                    .update();
            return published;
        });
        return told == null ? 0 : told;
    }

    /** What the machines of each owner in this time zone earned in the week, for those that earned something, by owner id. */
    private TreeMap<String, Earned> earnedBy(LocalDate week, ZoneId zone) {
        var byHost = new java.util.HashMap<UUID, Long>();
        jdbc.sql("""
                        select owner_id, sum(case direction when 'credit' then amount_paise else -amount_paise end) as net
                        from billing.ledger_entries
                        where account = :account and ref_type in (:refs) and created_at >= :from and created_at < :to
                        group by owner_id
                        """)
                .param("account", Account.HOST_PAYABLE.dbValue)
                .param("refs", HostPayoutService.EARNING_REFS)
                .param("from", Timestamp.from(week.atStartOfDay(zone).toInstant()))
                .param("to", Timestamp.from(week.plusWeeks(1).atStartOfDay(zone).toInstant()))
                .query(rs -> {
                    byHost.put(rs.getObject("owner_id", UUID.class), rs.getLong("net"));
                });
        var earned = new TreeMap<String, Earned>();
        var ownersOf = owners.ownersOf(byHost.keySet());
        var where = profiles.of(Set.copyOf(ownersOf.values()));
        ownersOf.entrySet().removeIf(each -> !where.get(each.getValue()).zone().equals(zone));
        ownersOf.forEach((host, owner) -> earned.merge(
                owner.toString(),
                new Earned(byHost.get(host), byHost.get(host) > 0 ? 1 : 0),
                (one, other) -> new Earned(one.netPaise() + other.netPaise(), one.machines() + other.machines())));
        earned.values().removeIf(total -> total.netPaise() <= 0);
        return earned;
    }
}
