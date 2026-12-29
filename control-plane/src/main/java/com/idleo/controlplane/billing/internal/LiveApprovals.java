package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.billing.LiveMoney;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** The approvals real money waits for, and their record: append-only, each what its latest row says. */
@Component
class LiveApprovals implements LiveMoney {

    /** The newest date a document may carry is today where it was signed; India is where ours are. */
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    enum Approval {
        RAZORPAY_PAYMENTS("razorpay-payments", "Razorpay's approval to collect from renters", Way.PAYMENTS),
        RAZORPAYX_PAYOUTS("razorpayx-payouts", "Razorpay's approval to pay hosts through RazorpayX", Way.PAYOUTS),
        CHARTERED_ACCOUNTANT("ca", "the chartered accountant's opinion", Way.PAYMENTS, Way.PAYOUTS),
        LAWYER("lawyer", "the lawyer's opinion", Way.PAYMENTS, Way.PAYOUTS);

        final String key;
        final String words;
        final Set<Way> needs;

        Approval(String key, String words, Way first, Way... more) {
            this.key = key;
            this.words = words;
            this.needs = EnumSet.of(first, more);
        }

        static Optional<Approval> of(String key) {
            return Arrays.stream(values())
                    .filter(approval -> approval.key.equals(key))
                    .findFirst();
        }
    }

    /** One row of the record. */
    record Recorded(
            UUID id,
            Approval approval,
            String action,
            @Nullable String document,
            @Nullable LocalDate documentDate,
            @Nullable String givenBy,
            String reason,
            UUID recordedBy,
            Instant recordedAt) {

        boolean stands() {
            return action.equals("recorded");
        }
    }

    private final JdbcClient jdbc;
    private final AuditTrail audit;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;

    LiveApprovals(JdbcClient jdbc, AuditTrail audit, TransactionTemplate transactions, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.transactions = transactions;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public Optional<String> missing(Way way) {
        var standing = standing().keySet();
        var missing = Arrays.stream(Approval.values())
                .filter(approval -> approval.needs.contains(way) && !standing.contains(approval))
                .map(approval -> approval.words)
                .collect(Collectors.joining(", "));
        return missing.isEmpty()
                ? Optional.empty()
                : Optional.of("Real money waits until these are recorded: " + missing + ".");
    }

    /** Each approval now on record. */
    Map<Approval, Recorded> standing() {
        return jdbc.sql("""
                        select distinct on (approval) * from billing.live_money_approvals
                        order by approval, recorded_at desc, id desc
                        """).query(LiveApprovals::row).list().stream()
                .filter(Recorded::stands)
                .collect(Collectors.toMap(Recorded::approval, row -> row));
    }

    void record(
            Approval approval,
            String document,
            LocalDate documentDate,
            String givenBy,
            String reason,
            AuditTrail.Actor admin) {
        if (documentDate.isAfter(LocalDate.ofInstant(clock.instant(), ZONE))) {
            throw ApiProblem.invalid("documentDate", "A document can't be dated after today.");
        }
        write(approval, "recorded", document.strip(), documentDate, givenBy.strip(), reason, admin);
    }

    /** Takes an approval back, at once: money it was needed for stops moving. */
    void withdraw(Approval approval, String reason, AuditTrail.Actor admin) {
        if (!standing().containsKey(approval)) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, "It isn't on record.");
        }
        write(approval, "withdrawn", null, null, null, reason, admin);
    }

    private void write(
            Approval approval,
            String action,
            @Nullable String document,
            @Nullable LocalDate documentDate,
            @Nullable String givenBy,
            String reason,
            AuditTrail.Actor admin) {
        transactions.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into billing.live_money_approvals
                                (id, approval, action, document, document_date, given_by, reason, recorded_by,
                                 recorded_at)
                            values (:id, :approval, :action, :document, :date, :givenBy, :reason, :by, :now)
                            """)
                    .param("id", ids.newId())
                    .param("approval", approval.key)
                    .param("action", action)
                    .param("document", document)
                    .param("date", documentDate == null ? null : Date.valueOf(documentDate))
                    .param("givenBy", givenBy)
                    .param("reason", reason)
                    .param("by", admin.userId())
                    .param("now", Timestamp.from(clock.instant()))
                    .update();
            // Who gave it is a person's name, which the log doesn't keep: the record has it.
            audit.record(new AuditTrail.Entry(
                    admin,
                    action.equals("recorded") ? "live_money.record" : "live_money.withdraw",
                    "live_money_approval",
                    approval.key,
                    reason,
                    null,
                    documentDate == null
                            ? Map.of("action", action)
                            : Map.of("action", action, "documentDate", documentDate.toString())));
        });
    }

    private static Recorded row(ResultSet row, int index) throws SQLException {
        var date = row.getDate("document_date");
        return new Recorded(
                row.getObject("id", UUID.class),
                Approval.of(row.getString("approval")).orElseThrow(),
                row.getString("action"),
                row.getString("document"),
                date == null ? null : date.toLocalDate(),
                row.getString("given_by"),
                row.getString("reason"),
                row.getObject("recorded_by", UUID.class),
                row.getTimestamp("recorded_at").toInstant());
    }
}
