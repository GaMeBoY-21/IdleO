package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.LegalSettings;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MoneyText;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.Paise;
import com.idleo.controlplane.identity.AuditTrail;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Invoices, receipts and credit notes (ADR 0039), as {@code legal.invoicing} says:
 *
 * <ul>
 *   <li>{@code per_topup}: a tax invoice for each top-up, its GST inside what was paid; until we're registered for
 *       GST, a receipt that says "Not a tax invoice: GST registration pending" and charges none.
 *   <li>{@code monthly_usage}: a receipt for each top-up, and on the first of each month a tax invoice for the credit
 *       each renter used the month before (the charges' prices and their GST).
 *   <li>A credit note against any of them, for a refund or an admin's correction: a document is never cancelled by
 *       deleting it, and its number is never reused.
 * </ul>
 *
 * <p>Numbers are one gap-free sequence a financial year (April to March, in India's time): the year's counter row is
 * locked while a number is taken, in the same transaction as the document, so concurrent top-ups never skip or repeat
 * one. The document is kept whole as issued (seller, buyer, lines, totals), and the PDF and the JSON are made from it.
 */
@Service
class Invoices {

    static final ZoneId INDIA = Periods.INDIA;
    static final String NOT_A_TAX_INVOICE = "Not a tax invoice: GST registration pending";

    private static final Logger log = LoggerFactory.getLogger(Invoices.class);

    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final OneAtATime oneAtATime;
    private final Clock clock;
    private final Gst gst;
    private final Taxes taxes;
    private final IndiaTaxRules india;
    private final AccountProfiles profiles;
    private final AuditTrail audit;
    private final TransactionTemplate transactions;
    private final JsonMapper json = JsonMapper.builder().build();

    Invoices(
            JdbcClient jdbc,
            IdGenerator ids,
            OneAtATime oneAtATime,
            Clock clock,
            Gst gst,
            Taxes taxes,
            IndiaTaxRules india,
            AccountProfiles profiles,
            AuditTrail audit,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.oneAtATime = oneAtATime;
        this.clock = clock;
        this.gst = gst;
        this.taxes = taxes;
        this.india = india;
        this.profiles = profiles;
        this.audit = audit;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    enum Kind {
        TAX_INVOICE("tax_invoice", "Tax invoice"),
        RECEIPT("receipt", "Receipt"),
        USAGE_INVOICE("usage_invoice", "Tax invoice for credit used"),
        CREDIT_NOTE("credit_note", "Credit note");

        final String dbValue;
        final String title;

        Kind(String dbValue, String title) {
            this.dbValue = dbValue;
            this.title = title;
        }

        static Kind fromDb(String value) {
            for (var kind : values()) {
                if (kind.dbValue.equals(value)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("unknown invoice kind " + value);
        }
    }

    /** A document as issued. */
    record Invoice(
            UUID id,
            String number,
            Kind kind,
            UUID userId,
            @Nullable UUID topUpId,
            @Nullable UUID creditNoteFor,
            Money taxable,
            Money cgst,
            Money sgst,
            Money igst,
            Money salesTax,
            Money total,
            ObjectNode document,
            Instant issuedAt) {}

    /** The amounts of one document: India's GST in its parts, or one tax elsewhere (ADR 0066), never both. */
    record Totals(Money taxable, Gst.Split gst, Money salesTax) {

        static Totals india(Money taxable, Gst.Split gst) {
            return new Totals(taxable, gst, taxable.none());
        }

        static Totals elsewhere(Money taxable, Money salesTax) {
            return new Totals(taxable, Gst.Split.NONE, salesTax);
        }

        Money total() {
            return taxable.currency().equals(Paise.INR) ? taxable.plus(gst.total()) : taxable.plus(salesTax);
        }
    }

    /** How many credit notes this invoice has. */
    long creditNotes(UUID invoiceId) {
        return jdbc.sql("select count(*) from billing.invoices where credit_note_for = :id")
                .param("id", invoiceId)
                .query(Long.class)
                .single();
    }

    /** The document for a top-up just credited, in the caller's transaction: once a top-up. */
    @Transactional(propagation = Propagation.MANDATORY)
    Invoice forTopUp(TopUps.TopUp topUp, PaymentProvider.@Nullable Buyer buyer) {
        var rules = taxes.of(topUp.userId(), topUp.amount());
        var made = rules.document(topUp, buyer);
        var existing = jdbc.sql("select id from billing.invoices where topup_id = :topUpId and kind = :kind")
                .param("topUpId", topUp.id())
                .param("kind", made.kind().dbValue)
                .query(UUID.class)
                .optional();
        if (existing.isPresent()) {
            return find(existing.get()).orElseThrow();
        }
        var payment = json.createObjectNode();
        payment.put(topUp.provider().code() + "PaymentId", topUp.paymentId());
        payment.put("method", topUp.method());
        return issue(
                made.kind(),
                topUp.userId(),
                topUp.id(),
                null,
                null,
                null,
                made.totals(),
                List.of(made.line()),
                payment,
                document -> rules.parties(document, topUp.userId(), buyer));
    }

    /**
     * A credit note for {@code amount} of an invoice (a refund, or an admin's correction), its GST in the same
     * proportion as the invoice's. Never more than the invoice less earlier credit notes against it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    Invoice creditNote(UUID invoiceId, Money amount, String reason) {
        return creditNote(invoiceId, amount, null, reason);
    }

    /** The same, where {@code salesTax} of the amount is the tax that went back with it (ADR 0066). */
    @Transactional(propagation = Propagation.MANDATORY)
    Invoice creditNote(UUID invoiceId, Money amount, @Nullable Money salesTax, String reason) {
        var original = find(invoiceId).orElseThrow(() -> new IllegalArgumentException("no invoice " + invoiceId));
        if (original.kind() == Kind.CREDIT_NOTE) {
            throw new IllegalArgumentException("a credit note can't be credited");
        }
        long credited = jdbc.sql("""
                        select coalesce(sum(total_paise), 0) from billing.invoices
                        where credit_note_for = :id and kind = 'credit_note'
                        """).param("id", invoiceId).query(Long.class).single();
        if (!amount.isPositive()
                || amount.minorUnits() + credited > original.total().minorUnits()) {
            throw new IllegalArgumentException("a credit note is more than zero and at most what's left of invoice "
                    + original.number() + ": "
                    + MoneyText.format(
                            original.total().withMinorUnits(original.total().minorUnits() - credited)));
        }
        if (!amount.currency().equals(Paise.INR)) {
            var tax = salesTax != null
                    ? salesTax
                    : amount.withMinorUnits(
                            Math.multiplyExact(original.salesTax().minorUnits(), amount.minorUnits())
                                    / original.total().minorUnits());
            return creditNote(original, Totals.elsewhere(amount.minus(tax), tax), reason);
        }
        // The same share of each tax as the whole invoice had.
        Gst.Split tax = Gst.Split.NONE;
        if (original.total().isPositive()) {
            long cgst = Math.multiplyExact(original.cgst().minorUnits(), amount.minorUnits())
                    / original.total().minorUnits();
            long sgst = Math.multiplyExact(original.sgst().minorUnits(), amount.minorUnits())
                    / original.total().minorUnits();
            long igst = Math.multiplyExact(original.igst().minorUnits(), amount.minorUnits())
                    / original.total().minorUnits();
            tax = new Gst.Split(Paise.of(cgst), Paise.of(sgst), Paise.of(igst));
        }
        return creditNote(original, Totals.india(amount.minus(tax.total()), tax), reason);
    }

    /** It names the same seller and buyer as the document it's against, as they were then. */
    private Invoice creditNote(Invoice original, Totals totals, String reason) {
        var note = json.createObjectNode();
        note.put("against", original.number());
        note.put("reason", reason.strip());
        return issue(
                Kind.CREDIT_NOTE,
                original.userId(),
                original.topUpId(),
                original.id(),
                null,
                null,
                totals,
                List.of("Credit against " + original.number() + ": " + reason.strip()),
                note,
                document -> {
                    if (totals.taxable().currency().equals(Paise.INR)) {
                        india.parties(document, original.userId(), null);
                        return;
                    }
                    for (var field : List.of("seller", "buyer", "taxName")) {
                        document.set(field, original.document().path(field));
                    }
                });
    }

    /** An admin's credit note, audited with its reason in the same transaction. */
    Invoice creditNoteByAdmin(UUID invoiceId, Money amount, String reason, AuditTrail.Actor actor) {
        return Objects.requireNonNull(transactions.execute(status -> {
            var note = creditNote(invoiceId, amount, reason);
            audit.record(new AuditTrail.Entry(
                    actor,
                    "invoice.credit_note",
                    "invoice",
                    invoiceId.toString(),
                    reason.strip(),
                    Map.of(),
                    Map.of("creditNote", note.number(), "amountPaise", amount.minorUnits())));
            return note;
        }));
    }

    /**
     * {@code monthly_usage}: on the first of each month, a tax invoice for each renter's credit used the month before,
     * from the ledger's session charges (their prices and the GST they carried). Once a renter a month.
     */
    @Scheduled(cron = "${billing.invoices.usage-cron}", zone = "Asia/Kolkata")
    void monthly() {
        if (gst.settings().mode() == LegalSettings.InvoiceMode.MONTHLY_USAGE) {
            // One instance at a time (ADR 0047): each renter's month is issued once anyway (a unique index), but two
            // at once would race on the same renters and throw on the loser's.
            oneAtATime.run(
                    "billing:usage-invoices",
                    () -> usage(YearMonth.from(clock.instant().atZone(INDIA)).minusMonths(1)));
        }
    }

    /** The usage invoices for {@code month}; how many were issued now. */
    int usage(YearMonth month) {
        var start = month.atDay(1).atStartOfDay(INDIA).toInstant();
        var end = month.plusMonths(1).atDay(1).atStartOfDay(INDIA).toInstant();
        // Each renter's charges in the month: what the hosts and the platform took (the price before GST) and the
        // GST owed or carried.
        var used = jdbc.sql("""
                        select r.owner_id as user_id,
                               coalesce(sum(o.amount_paise) filter (where o.account in ('host_payable', 'platform_revenue')
                                                                     and o.direction = 'credit'), 0)
                             - coalesce(sum(o.amount_paise) filter (where o.account in ('host_payable', 'platform_revenue')
                                                                     and o.direction = 'debit'), 0) as taxable,
                               coalesce(sum(case o.direction when 'credit' then o.amount_paise else -o.amount_paise end)
                                        filter (where o.account = 'tax_cgst'), 0) as cgst,
                               coalesce(sum(case o.direction when 'credit' then o.amount_paise else -o.amount_paise end)
                                        filter (where o.account = 'tax_sgst'), 0) as sgst,
                               coalesce(sum(case o.direction when 'credit' then o.amount_paise else -o.amount_paise end)
                                        filter (where o.account = 'tax_igst'), 0) as igst
                        from (select distinct txn_id, owner_id from billing.ledger_entries
                              where ref_type in ('session', 'session_refund') and currency = 'INR'
                                and account in ('renter_wallet', 'renter_purchased')
                                and created_at >= :start and created_at < :end) r
                        join billing.ledger_entries o on o.txn_id = r.txn_id and o.currency = 'INR'
                        group by r.owner_id
                        """)
                .param("start", Timestamp.from(start))
                .param("end", Timestamp.from(end))
                .query((rs, n) -> new Object[] {
                    rs.getObject("user_id", UUID.class),
                    rs.getLong("taxable"),
                    rs.getLong("cgst"),
                    rs.getLong("sgst"),
                    rs.getLong("igst")
                })
                .list();
        int issued = 0;
        for (var row : used) {
            var userId = (UUID) row[0];
            long taxable = (long) row[1];
            if (taxable <= 0) {
                continue;
            }
            var totals = Totals.india(
                    Paise.of(taxable),
                    new Gst.Split(Paise.of((long) row[2]), Paise.of((long) row[3]), Paise.of((long) row[4])));
            var made = transactions.execute(status -> {
                var exists = jdbc.sql("""
                                select exists (select 1 from billing.invoices
                                               where user_id = :userId and kind = 'usage_invoice'
                                                 and period_start = :start)
                                """)
                        .param("userId", userId)
                        .param("start", Timestamp.from(start))
                        .query(Boolean.class)
                        .single();
                if (exists) {
                    return false;
                }
                issue(
                        Kind.USAGE_INVOICE,
                        userId,
                        null,
                        null,
                        start,
                        end,
                        totals,
                        List.of("GPU compute on IdleO, "
                                + month.getMonth()
                                        .getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
                                + " " + month.getYear()),
                        json.createObjectNode(),
                        document -> india.parties(document, userId, null));
                return true;
            });
            if (Boolean.TRUE.equals(made)) {
                issued++;
            }
        }
        log.info("Issued {} usage invoices for {}", issued, month);
        return issued;
    }

    private Invoice issue(
            Kind kind,
            UUID userId,
            @Nullable UUID topUpId,
            @Nullable UUID creditNoteFor,
            @Nullable Instant periodStart,
            @Nullable Instant periodEnd,
            Totals totals,
            List<String> lines,
            ObjectNode extra,
            Consumer<ObjectNode> parties) {
        var issuedAt = Instant.now(clock);
        var year = financialYear(issuedAt);
        jdbc.sql("insert into billing.invoice_counters (financial_year, last_number) values (:year, 0)"
                        + " on conflict (financial_year) do nothing")
                .param("year", year)
                .update();
        long sequence = jdbc.sql("""
                        update billing.invoice_counters set last_number = last_number + 1
                        where financial_year = :year returning last_number
                        """).param("year", year).query(Long.class).single();
        var settings = gst.settings();
        var number = settings.numberPrefix() + year.substring(2, 4) + year.substring(5, 7) + "-"
                + String.format("%06d", sequence);
        var id = ids.newId();
        var document = document(
                kind, number, issuedAt, userId, periodStart, periodEnd, totals, lines, extra, creditNoteFor, parties);
        jdbc.sql("""
                        insert into billing.invoices
                            (id, number, financial_year, sequence, kind, user_id, topup_id, credit_note_for,
                             period_start, period_end, taxable_paise, cgst_paise, sgst_paise, igst_paise,
                             sales_tax_minor, total_paise, currency, document, issued_at)
                        values (:id, :number, :year, :sequence, :kind, :userId, :topUpId, :creditNoteFor,
                                :periodStart, :periodEnd, :taxable, :cgst, :sgst, :igst, :salesTax, :total, :currency,
                                cast(:document as jsonb), :issuedAt)
                        """)
                .param("id", id)
                .param("number", number)
                .param("year", year)
                .param("sequence", sequence)
                .param("kind", kind.dbValue)
                .param("userId", userId)
                .param("topUpId", topUpId)
                .param("creditNoteFor", creditNoteFor)
                .param("periodStart", periodStart == null ? null : Timestamp.from(periodStart))
                .param("periodEnd", periodEnd == null ? null : Timestamp.from(periodEnd))
                .param("taxable", totals.taxable().minorUnits())
                .param("cgst", totals.gst().cgst().minorUnits())
                .param("sgst", totals.gst().sgst().minorUnits())
                .param("igst", totals.gst().igst().minorUnits())
                .param("salesTax", totals.salesTax().minorUnits())
                .param("currency", totals.taxable().currencyCode())
                .param("total", totals.total().minorUnits())
                .param("document", json.writeValueAsString(document))
                .param("issuedAt", Timestamp.from(issuedAt))
                .update();
        return find(id).orElseThrow();
    }

    /** The financial year, April to March in India's time: {@code 2026-27} for any day from 1 April 2026 to 31 March 2027. */
    static String financialYear(Instant at) {
        return com.idleo.controlplane.billing.FinancialYear.of(at).name();
    }

    private ObjectNode document(
            Kind kind,
            String number,
            Instant issuedAt,
            UUID userId,
            @Nullable Instant periodStart,
            @Nullable Instant periodEnd,
            Totals totals,
            List<String> lines,
            ObjectNode extra,
            @Nullable UUID creditNoteFor,
            Consumer<ObjectNode> parties) {
        var settings = gst.settings();
        var root = json.createObjectNode();
        root.put("kind", kind.dbValue);
        boolean india = totals.taxable().currency().equals(Paise.INR);
        root.put(
                "title",
                !india || settings.registered() ? kind.title : (kind == Kind.CREDIT_NOTE ? "Credit note" : "Receipt"));
        root.put("currency", totals.taxable().currencyCode());
        root.put("timeZone", profiles.of(userId).zone().getId());
        root.put("language", profiles.of(userId).language().toLanguageTag());
        root.put("number", number);
        root.put("issuedAt", issuedAt.toString());
        parties.accept(root);
        if (periodStart != null && periodEnd != null) {
            root.put("periodStart", periodStart.toString());
            root.put("periodEnd", periodEnd.toString());
        }
        var rate = settings.registered() ? settings.gstRatePercent() : 0;
        var items = root.putArray("lines");
        for (var text : lines) {
            var line = items.addObject();
            line.put("description", text);
            line.put("taxablePaise", totals.taxable().minorUnits());
            line.put("totalPaise", totals.total().minorUnits());
            if (!india) {
                line.put("salesTax", totals.salesTax().minorUnits());
                continue;
            }
            line.put("sac", settings.sac());
            line.put("gstPercent", totals.gst().total().isPositive() ? rate : 0);
            line.put("cgstPaise", totals.gst().cgst().minorUnits());
            line.put("sgstPaise", totals.gst().sgst().minorUnits());
            line.put("igstPaise", totals.gst().igst().minorUnits());
        }
        var sums = root.putObject("totals");
        sums.put("taxablePaise", totals.taxable().minorUnits());
        if (india) {
            sums.put("cgstPaise", totals.gst().cgst().minorUnits());
            sums.put("sgstPaise", totals.gst().sgst().minorUnits());
            sums.put("igstPaise", totals.gst().igst().minorUnits());
        } else {
            sums.put("salesTax", totals.salesTax().minorUnits());
        }
        sums.put("totalPaise", totals.total().minorUnits());
        root.set(kind == Kind.CREDIT_NOTE ? "creditNote" : "payment", extra);
        if (creditNoteFor != null) {
            root.put("creditNoteFor", creditNoteFor.toString());
        }
        root.put("closedLoop", "IdleO credit is spent only on IdleO; it can't be withdrawn as cash or transferred.");
        return root;
    }

    /** The tax invoice or receipt issued for a top-up, which its credit notes go against. */
    Optional<Invoice> ofTopUp(UUID topUpId) {
        return jdbc.sql(
                        "select * from billing.invoices where topup_id = :topUpId and kind in ('tax_invoice', 'receipt')")
                .param("topUpId", topUpId)
                .query((rs, n) -> invoice(rs))
                .optional();
    }

    /** {@link #ofTopUp} for a page of top-ups, in one query; one with no document isn't in it. */
    Map<UUID, Invoice> ofTopUps(List<UUID> topUpIds) {
        if (topUpIds.isEmpty()) {
            return Map.of();
        }
        var found = jdbc.sql(
                        "select * from billing.invoices where topup_id in (:topUpIds) and kind in ('tax_invoice', 'receipt')")
                .param("topUpIds", topUpIds)
                .query((rs, n) -> invoice(rs))
                .list();
        var byTopUp = new HashMap<UUID, Invoice>();
        found.forEach(invoice -> byTopUp.put(invoice.topUpId(), invoice));
        return byTopUp;
    }

    Optional<Invoice> find(UUID id) {
        return jdbc.sql("select * from billing.invoices where id = :id")
                .param("id", id)
                .query((rs, n) -> invoice(rs))
                .optional();
    }

    List<Invoice> ofUser(UUID userId) {
        return jdbc.sql("select * from billing.invoices where user_id = :userId order by issued_at desc, id desc")
                .param("userId", userId)
                .query((rs, n) -> invoice(rs))
                .list();
    }

    /** One row of {@code billing.invoices} as a document. */
    Invoice mapped(java.sql.ResultSet rs) throws java.sql.SQLException {
        return invoice(rs);
    }

    private Invoice invoice(java.sql.ResultSet rs) throws java.sql.SQLException {
        var currency = rs.getString("currency");
        return new Invoice(
                rs.getObject("id", UUID.class),
                rs.getString("number"),
                Kind.fromDb(rs.getString("kind")),
                rs.getObject("user_id", UUID.class),
                rs.getObject("topup_id", UUID.class),
                rs.getObject("credit_note_for", UUID.class),
                Money.of(rs.getLong("taxable_paise"), currency),
                Money.of(rs.getLong("cgst_paise"), currency),
                Money.of(rs.getLong("sgst_paise"), currency),
                Money.of(rs.getLong("igst_paise"), currency),
                Money.of(rs.getLong("sales_tax_minor"), currency),
                Money.of(rs.getLong("total_paise"), currency),
                (ObjectNode) json.readTree(rs.getString("document")),
                rs.getTimestamp("issued_at").toInstant());
    }
}
