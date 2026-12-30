package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.ControlRoom;
import com.idleo.controlplane.notifications.EmailNotSent;
import com.idleo.controlplane.notifications.EmailPriority;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Every email goes through here to the one {@link EmailSender} (ADR 0105): it counts the day's (UTC), and holds what
 * can wait once its share is used, so sending by itself never uses up the provider's daily limit. {@code
 * notifications.emails.today} and {@code notifications.emails.daily_limit} are what the alert compares. A development
 * stack on a real service has its free plan's limit on top (ADR 0067), which nothing passes.
 */
@Component
@EnableConfigurationProperties(EmailBudgetProperties.class)
class DailyEmails implements ControlRoom.HealthSource {

    private final EmailSender sender;
    private final EmailBudgetProperties properties;
    private final @Nullable EmailFreeTierProperties freePlan;
    private final JdbcClient jdbc;
    private final TransactionTemplate own;
    private final Clock clock;

    DailyEmails(
            EmailSender sender,
            EmailBudgetProperties properties,
            ObjectProvider<EmailFreeTierProperties> freePlan,
            JdbcClient jdbc,
            PlatformTransactionManager transactions,
            Clock clock,
            MeterRegistry registry) {
        this.sender = sender;
        this.properties = properties;
        this.freePlan = freePlan.getIfAvailable();
        this.jdbc = jdbc;
        this.clock = clock;
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        Gauge.builder("notifications.emails.today", this::today)
                .description("Emails handed to the mail server today (UTC)")
                .register(registry);
        Gauge.builder("notifications.emails.daily_limit", this::limit)
                .description("The most the mail provider's plan takes in a day")
                .register(registry);
    }

    /**
     * Sends it now, or holds it.
     *
     * @throws EmailNotSent {@code HELD} until tomorrow once this priority's share of the day is used
     * @throws EmailSender.EmailFailedException when the mail server didn't take it
     */
    void send(EmailSender.Email email, EmailPriority priority) {
        int most = switch (priority) {
            case ESSENTIAL -> freePlan == null ? Integer.MAX_VALUE : freePlan.perDay();
            case ORDINARY -> Math.min(properties.ordinaryUpTo(), limit());
            case CAN_WAIT -> Math.min(properties.canWaitUpTo(), limit());
        };
        // Counted before it's sent, and kept if it fails: the provider may have counted it too.
        var counted = own.execute(status -> most == 0
                ? 0
                : jdbc.sql("""
                                insert into notifications.email_days as today (day, emails) values (:day, 1)
                                on conflict (day) do update set emails = today.emails + 1 where today.emails < :most
                                """).param("day", day()).param("most", most).update());
        if (counted == null || counted == 0) {
            if (priority == EmailPriority.ESSENTIAL) {
                // Only a free plan stops these, and whoever asked hears what a refusal by the mail server would say.
                throw new EmailSender.EmailFailedException(
                        "The day's free emails are used up", new IllegalStateException("over the free plan's limit"));
            }
            throw new EmailNotSent(EmailNotSent.Why.HELD, tomorrow(), null);
        }
        sender.send(email);
    }

    private int limit() {
        return freePlan == null ? properties.limit() : Math.min(properties.limit(), freePlan.perDay());
    }

    private LocalDate day() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private Instant tomorrow() {
        return day().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private double today() {
        return jdbc.sql("select emails from notifications.email_days where day = :day")
                .param("day", day())
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    @Override
    public List<ControlRoom.Check> checks(Instant now) {
        var sent = (long) today();
        return List.of(new ControlRoom.Check(
                "email today", sent < limit() * 4L / 5, sent + " of " + limit() + " emails today"));
    }
}
