package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.Standby;
import com.idleo.controlplane.billing.CostMeter;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** What paying hosts costs, which no one session pays for: payouts sent, and the outside checks of UPI IDs and PANs. */
@Component
class PayoutsCostMeter implements CostMeter {

    private final JdbcClient jdbc;

    PayoutsCostMeter(@Standby JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Counted> between(Instant from, Instant to) {
        return List.of(
                new Counted("payout", count("payouts.payouts where sent_at >= :from and sent_at < :to", from, to)),
                new Counted(
                        "upi-check",
                        count(
                                "payouts.methods where validation_id is not null"
                                        + " and checked_at >= :from and checked_at < :to",
                                from,
                                to)),
                new Counted(
                        "pan-check",
                        count(
                                "payouts.pans where checked <> 'not_checked'"
                                        + " and submitted_at >= :from and submitted_at < :to",
                                from,
                                to)));
    }

    private long count(String what, Instant from, Instant to) {
        return jdbc.sql("select count(*) from " + what)
                .param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to))
                .query(Long.class)
                .single();
    }
}
