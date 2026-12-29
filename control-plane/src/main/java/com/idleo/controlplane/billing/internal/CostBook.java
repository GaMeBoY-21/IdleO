package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What an admin types for the profit report (ADR 0100): the price of each thing we count but no invoice reaches us for,
 * and each month's fixed costs. Append-only and audited: what stands is the latest.
 */
@Component
class CostBook {

    /** A price that stands: whole paise in the unit its name says, or basis points; {@code setBy} null for the first. */
    record Assumption(
            String price, long value, String note, @Nullable UUID setBy, Instant setAt) {}

    record FixedCost(String item, long amountPaise, String note, UUID setBy, Instant setAt) {}

    private final JdbcClient jdbc;
    private final AuditTrail audit;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;

    CostBook(JdbcClient jdbc, AuditTrail audit, TransactionTemplate transactions, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
    }

    void price(String price, long value, String note, AuditTrail.Actor admin) {
        transactions.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into billing.cost_assumptions (id, price, value, note, set_by, set_at)
                            values (:id, :price, :value, :note, :by, :now)
                            """)
                    .param("id", ids.newId())
                    .param("price", price)
                    .param("value", value)
                    .param("note", note)
                    .param("by", admin.userId())
                    .param("now", Timestamp.from(clock.instant()))
                    .update();
            audit.record(new AuditTrail.Entry(
                    admin, "costs.price", "cost_assumption", price, note, null, Map.of("value", value)));
        });
    }

    /** An item's cost in a month; 0 takes it off. */
    void fixed(YearMonth month, String item, long amountPaise, String note, AuditTrail.Actor admin) {
        transactions.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into billing.fixed_costs (id, month, item, amount_paise, note, set_by, set_at)
                            values (:id, :month, :item, :amount, :note, :by, :now)
                            """)
                    .param("id", ids.newId())
                    .param("month", Date.valueOf(month.atDay(1)))
                    .param("item", item)
                    .param("amount", amountPaise)
                    .param("note", note)
                    .param("by", admin.userId())
                    .param("now", Timestamp.from(clock.instant()))
                    .update();
            audit.record(new AuditTrail.Entry(
                    admin,
                    "costs.fixed",
                    "fixed_cost",
                    month.toString(),
                    note,
                    null,
                    Map.of("item", item, "amountPaise", amountPaise)));
        });
    }

    /** Every price that stands, read through {@code from}: the primary after a write, the standby for a report. */
    static List<Assumption> prices(JdbcClient from) {
        return from.sql("""
                        select distinct on (price) price, value, note, set_by, set_at from billing.cost_assumptions
                        order by price, set_at desc, id desc
                        """)
                .query((rs, n) -> new Assumption(
                        rs.getString("price"),
                        rs.getLong("value"),
                        rs.getString("note"),
                        rs.getObject("set_by", UUID.class),
                        rs.getTimestamp("set_at").toInstant()))
                .list();
    }

    /** The latest month up to {@code month} that has any cost typed, or null. */
    static @Nullable YearMonth latestMonth(JdbcClient from, YearMonth month) {
        return from.sql("select month from billing.fixed_costs where month <= :month order by month desc limit 1")
                .param("month", Date.valueOf(month.atDay(1)))
                .query((rs, n) -> YearMonth.from(rs.getDate("month").toLocalDate()))
                .optional()
                .orElse(null);
    }

    /** A month's items as they stand, the ones taken off left out. */
    static List<FixedCost> fixedIn(JdbcClient from, YearMonth month) {
        return from
                .sql("""
                        select distinct on (item) item, amount_paise, note, set_by, set_at from billing.fixed_costs
                        where month = :month
                        order by item, set_at desc, id desc
                        """)
                .param("month", Date.valueOf(month.atDay(1)))
                .query((rs, n) -> new FixedCost(
                        rs.getString("item"),
                        rs.getLong("amount_paise"),
                        rs.getString("note"),
                        rs.getObject("set_by", UUID.class),
                        rs.getTimestamp("set_at").toInstant()))
                .list()
                .stream()
                .filter(cost -> cost.amountPaise() > 0)
                .toList();
    }
}
