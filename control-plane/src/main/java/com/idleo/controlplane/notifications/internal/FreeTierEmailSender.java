package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.ControlRoom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Email from a development stack through a real provider (docs/runbooks/real-services.md): to one address only, and at most
 * {@code notifications.email.free-tier.per-day} a day. One over the limit fails like one the mail server refused, so it's
 * tried again and goes out the next day.
 */
@Component
@Primary
@ConditionalOnProperty("notifications.email.free-tier.per-day")
@EnableConfigurationProperties(EmailFreeTierProperties.class)
class FreeTierEmailSender implements EmailSender, ControlRoom.HealthSource {

    private static final Logger log = LoggerFactory.getLogger(FreeTierEmailSender.class);

    private final SmtpEmailSender smtp;
    private final EmailFreeTierProperties properties;
    private final JdbcClient jdbc;
    private final TransactionTemplate own;
    private final Clock clock;

    FreeTierEmailSender(
            SmtpEmailSender smtp,
            EmailFreeTierProperties properties,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            Clock clock) {
        this.smtp = smtp;
        this.properties = properties;
        this.jdbc = jdbc;
        this.clock = clock;
        this.own = new TransactionTemplate(transactionManager);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void send(Email email) {
        if (!email.to().strip().equalsIgnoreCase(properties.onlyTo().strip())) {
            log.warn("Email {} not sent: the test sender delivers only to its owner's address", email.messageId());
            return;
        }
        // Counted before it's sent, and kept if it fails: the provider may have counted it too.
        var counted = own.execute(status -> jdbc.sql("""
                        insert into notifications.email_days as today (day, emails) values (:day, 1)
                        on conflict (day) do update set emails = today.emails + 1 where today.emails < :most
                        """)
                .param("day", today())
                .param("most", properties.perDay())
                .update());
        if (counted == null || counted == 0) {
            log.warn("Email {} not sent: {} have gone out today, the most", email.messageId(), properties.perDay());
            throw new EmailFailedException(
                    "The day's test emails are used up", new IllegalStateException("over the free tier's limit"));
        }
        smtp.send(email);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    @Override
    public List<ControlRoom.Check> checks(Instant now) {
        long sent = jdbc.sql("select emails from notifications.email_days where day = :day")
                .param("day", today())
                .query(Long.class)
                .optional()
                .orElse(0L);
        return List.of(new ControlRoom.Check(
                "test email",
                sent < properties.perDay() * 4L / 5,
                sent + " of " + properties.perDay() + " emails today"));
    }
}
