package com.idleo.controlplane.billing.internal;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What each laptop is due below a minor unit (ADR 0098), in six-thousandths of one, so that rounding its share down
 * never costs it more than one minor unit however many jobs it runs. Every change names the ledger transaction that
 * made it, and is made once.
 */
@Component
class HostRemainders {

    /** A minor unit in the units a share is worked out in: sixtieths, a percent at a time. */
    static final long UNITS = 60L * 100;

    /** What a transaction did: {@code entitled} units the laptop was due for {@code amount}, and the change carried. */
    record Change(long entitled, long amount, long delta) {}

    private final JdbcClient jdbc;

    HostRemainders(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What's carried for the laptop, holding its row until the transaction ends. */
    long lock(UUID hostId, String currency) {
        jdbc.sql("insert into billing.host_remainders (host_id, currency, units) values (:hostId, :currency, 0)"
                        + " on conflict do nothing")
                .param("hostId", hostId)
                .param("currency", currency)
                .update();
        return jdbc.sql("select units from billing.host_remainders where host_id = :hostId and currency = :currency"
                        + " for update")
                .param("hostId", hostId)
                .param("currency", currency)
                .query(Long.class)
                .single();
    }

    Optional<Change> change(UUID txnId, UUID hostId, String currency) {
        return jdbc.sql("select entitled, amount_paise, delta from billing.host_remainder_changes"
                        + " where txn_id = :txnId and host_id = :hostId and currency = :currency")
                .param("txnId", txnId)
                .param("hostId", hostId)
                .param("currency", currency)
                .query((rs, n) -> new Change(rs.getLong("entitled"), rs.getLong("amount_paise"), rs.getLong("delta")))
                .optional();
    }

    /** Records a change and moves what's carried by it. The caller holds the laptop's row ({@link #lock}). */
    void record(UUID txnId, UUID hostId, String currency, Change change) {
        jdbc.sql("insert into billing.host_remainder_changes (txn_id, host_id, currency, entitled, amount_paise, delta)"
                        + " values (:txnId, :hostId, :currency, :entitled, :amount, :delta)")
                .param("txnId", txnId)
                .param("hostId", hostId)
                .param("currency", currency)
                .param("entitled", change.entitled())
                .param("amount", change.amount())
                .param("delta", change.delta())
                .update();
        jdbc.sql("update billing.host_remainders set units = units + :delta"
                        + " where host_id = :hostId and currency = :currency")
                .param("delta", change.delta())
                .param("hostId", hostId)
                .param("currency", currency)
                .update();
    }
}
