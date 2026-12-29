package com.idleo.controlplane.payouts.internal;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.MoneyText;
import com.idleo.controlplane.Words;
import com.idleo.controlplane.billing.FinancialYear;
import com.idleo.controlplane.billing.PdfStyle;
import com.idleo.controlplane.billing.PdfText;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * A host's payout statement (ADR 0040), for Hosting, Payouts: every payout of a financial year, or of a month, that
 * didn't come back, with its gross, the tax deducted at source and the section it was deducted under, any fee, and the net paid;
 * then the year's totals. As CSV, and as a PDF drawn with PDFBox and the web app's faces embedded (as invoices are, {@link PdfStyle}).
 * The PAN shows only by its last four characters.
 */
@Component
class Statements {

    private static final float MARGIN = 48;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    private final JdbcClient jdbc;
    private final Pans pans;
    private final AccountProfiles profiles;
    private final Words words;

    Statements(JdbcClient jdbc, Pans pans, AccountProfiles profiles, Words words) {
        this.words = words;
        this.profiles = profiles;
        this.jdbc = jdbc;
        this.pans = pans;
    }

    /** One payout of the year. {@code status} is processed, or on its way. */
    record Line(
            UUID payoutId,
            Instant createdAt,
            @Nullable Instant processedAt,
            String status,
            long grossPaise,
            long tdsPaise,
            String tdsSection,
            long feePaise,
            long netPaise) {}

    /** What a statement covers: a financial year ({@code month} null), or one month where the host is. */
    record Period(String name, @Nullable YearMonth month) {

        static Period of(FinancialYear year) {
            return new Period(year.name(), null);
        }

        static Period of(YearMonth month) {
            return new Period(month.toString(), month);
        }
    }

    record Statement(
            Period period,
            String currency,
            AccountProfile reader,
            @Nullable String panLast4,
            @Nullable String panName,
            List<Line> lines,
            long grossPaise,
            long tdsPaise,
            long feePaise,
            long netPaise) {

        String words(long minorUnits) {
            return MoneyText.format(Money.of(minorUnits, currency));
        }

        boolean india() {
            return currency.equals("INR");
        }
    }

    Statement of(UUID userId, FinancialYear year) {
        return of(userId, Period.of(year));
    }

    Statement of(UUID userId, Period period) {
        var reader = profiles.of(userId);
        var month = period.month();
        var select = jdbc.sql("""
                        select id, created_at, processed_at, status, gross_paise, tds_paise, tds_section, fee_paise,
                               net_paise
                        from payouts.payouts
                        where user_id = :user and status not in (:returned)
                        """
                        + (month == null
                                ? "and financial_year = :year "
                                : "and created_at >= :from and created_at < :to ")
                        + "order by created_at, id")
                .param("user", userId)
                .param("returned", TaxDeduction.RETURNED);
        select = month == null
                ? select.param("year", period.name())
                : select.param("from", Timestamp.from(start(month, reader)))
                        .param("to", Timestamp.from(start(month.plusMonths(1), reader)));
        var lines = select.query((rs, n) -> new Line(
                        rs.getObject("id", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        instant(rs.getTimestamp("processed_at")),
                        rs.getString("status").equals("processed") ? "processed" : "on its way",
                        rs.getLong("gross_paise"),
                        rs.getLong("tds_paise"),
                        rs.getString("tds_section"),
                        rs.getLong("fee_paise"),
                        rs.getLong("net_paise")))
                .list();
        var pan = pans.find(userId).orElse(null);
        return new Statement(
                period,
                reader.currencyCode(),
                reader,
                pan == null ? null : pan.last4(),
                pan == null ? null : pan.name(),
                lines,
                lines.stream().mapToLong(Line::grossPaise).sum(),
                lines.stream().mapToLong(Line::tdsPaise).sum(),
                lines.stream().mapToLong(Line::feePaise).sum(),
                lines.stream().mapToLong(Line::netPaise).sum());
    }

    private static Instant start(YearMonth month, AccountProfile reader) {
        return month.atDay(1).atStartOfDay(reader.zone()).toInstant();
    }

    /** The months a statement can be downloaded for, newest first: those with a payout, and this one. */
    List<String> months(UUID userId, Instant now) {
        var zone = profiles.of(userId).zone();
        var months = new ArrayList<String>(jdbc.sql("""
                        select distinct to_char(created_at at time zone :zone, 'YYYY-MM') as month
                        from payouts.payouts where user_id = :user
                        order by month desc
                        """)
                .param("zone", zone.getId())
                .param("user", userId)
                .query(String.class)
                .list());
        var current = YearMonth.from(now.atZone(zone)).toString();
        if (!months.contains(current)) {
            months.addFirst(current);
        }
        return months;
    }

    private static @Nullable Instant instant(@Nullable Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    /** Amounts in paise and in rupees, so a spreadsheet adds them exactly. */
    byte[] csv(Statement statement) {
        var out = new StringBuilder();
        out.append("payout,created,processed,status,gross_paise,tds_paise,tds_section,fee_paise,net_paise,gross,tds,"
                + "net\n");
        for (var line : statement.lines()) {
            out.append(line.payoutId())
                    .append(',')
                    .append(line.createdAt())
                    .append(',')
                    .append(line.processedAt() == null ? "" : line.processedAt().toString())
                    .append(',')
                    .append(line.status())
                    .append(',')
                    .append(line.grossPaise())
                    .append(',')
                    .append(line.tdsPaise())
                    .append(',')
                    .append(line.tdsSection())
                    .append(',')
                    .append(line.feePaise())
                    .append(',')
                    .append(line.netPaise())
                    .append(',')
                    .append(quote(statement.words(line.grossPaise())))
                    .append(',')
                    .append(quote(statement.words(line.tdsPaise())))
                    .append(',')
                    .append(quote(statement.words(line.netPaise())))
                    .append('\n');
        }
        out.append("total,,,,")
                .append(statement.grossPaise())
                .append(',')
                .append(statement.tdsPaise())
                .append(",,")
                .append(statement.feePaise())
                .append(',')
                .append(statement.netPaise())
                .append(',')
                .append(quote(statement.words(statement.grossPaise())))
                .append(',')
                .append(quote(statement.words(statement.tdsPaise())))
                .append(',')
                .append(quote(statement.words(statement.netPaise())))
                .append('\n');
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    static String quote(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    byte[] pdf(Statement statement) {
        try (var pdf = new PDDocument();
                var out = new ByteArrayOutputStream()) {
            var regular = PdfStyle.font(pdf, "Inter-Regular.ttf");
            var bold = PdfStyle.font(pdf, "Inter-Bold.ttf");
            var info = pdf.getDocumentInformation();
            info.setTitle("IdleO payout statement " + statement.period().name());
            info.setProducer("IdleO");
            var page = new PDPage(PDRectangle.A4);
            pdf.addPage(page);
            var said = new PdfText(
                    pdf,
                    PdfText.reader(
                            statement.reader().language(), statement.reader().country()));
            var stream = new PDPageContentStream(pdf, page);
            float y = page.getMediaBox().getHeight() - MARGIN;
            try {
                y = PdfStyle.letterhead(stream, bold, y, MARGIN);
                y = text(statement, said, stream, bold, 18, y, "Payout statement");
                var month = statement.period().month();
                y = text(
                        statement,
                        said,
                        stream,
                        regular,
                        10,
                        y,
                        month == null
                                ? "Financial year " + statement.period().name() + " (1 April to 31 March)"
                                : "Month of "
                                        + MONTH.withLocale(statement.reader().language())
                                                .format(month));
                if (statement.panName() != null) {
                    y = text(
                            statement,
                            said,
                            stream,
                            regular,
                            10,
                            y,
                            statement.panName()
                                    + (statement.panLast4() == null
                                            ? ""
                                            : (statement.india() ? ", PAN ending " : ", tax number ending ")
                                                    + statement.panLast4()));
                }
                y -= 10;
                if (statement.india()) {
                    y = amount(
                            statement,
                            said,
                            stream,
                            bold,
                            y,
                            "Gross paid out",
                            statement.words(statement.grossPaise()));
                    y = amount(
                            statement,
                            said,
                            stream,
                            regular,
                            y,
                            "Tax deducted at source",
                            statement.words(statement.tdsPaise()));
                }
                if (statement.feePaise() > 0) {
                    y = amount(
                            statement, said, stream, regular, y, "Payout fees", statement.words(statement.feePaise()));
                }
                y = amount(
                        statement,
                        said,
                        stream,
                        bold,
                        y,
                        statement.india() ? "Net paid to your UPI ID" : "Paid to you",
                        statement.words(statement.netPaise()));
                y -= 14;
                stream.setNonStrokingColor(PdfStyle.LABEL);
                y = text(statement, said, stream, bold, 11, y, "Payouts");
                stream.setNonStrokingColor(PdfStyle.INK);
                if (statement.lines().isEmpty()) {
                    y = text(
                            statement,
                            said,
                            stream,
                            regular,
                            10,
                            y,
                            month == null ? "No payouts in this year." : "No payouts in this month.");
                }
                for (var line : statement.lines()) {
                    if (y < MARGIN + 40) {
                        stream.close();
                        page = new PDPage(PDRectangle.A4);
                        pdf.addPage(page);
                        stream = new PDPageContentStream(pdf, page);
                        y = page.getMediaBox().getHeight() - MARGIN;
                    }
                    y = text(
                            statement,
                            said,
                            stream,
                            regular,
                            9,
                            y,
                            DAY.withLocale(statement.reader().language())
                                            .withZone(statement.reader().zone())
                                            .format(line.createdAt())
                                    + "  " + line.status() + "  "
                                    + (statement.india()
                                            ? "gross " + statement.words(line.grossPaise()) + ", tax "
                                                    + statement.words(line.tdsPaise()) + " (section "
                                                    + line.tdsSection() + "), net "
                                            : "")
                                    + statement.words(line.netPaise()));
                }
                y -= 14;
                text(
                        statement,
                        said,
                        stream,
                        regular,
                        8,
                        y,
                        statement.india()
                                ? "Tax is deducted under the section shown and paid to the government in your PAN's name."
                                : "Nothing is kept back for tax: declare what you earn where you live.");
            } finally {
                stream.close();
            }
            pdf.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("a payout statement couldn't be drawn", e);
        }
    }

    private float text(
            Statement statement,
            PdfText said,
            PDPageContentStream stream,
            PDType0Font font,
            float size,
            float y,
            String text)
            throws IOException {
        float next = y - size * 1.45f;
        said.show(stream, font, size, MARGIN, next, words.in(statement.reader().language(), text));
        return next;
    }

    private float amount(
            Statement statement,
            PdfText said,
            PDPageContentStream stream,
            PDType0Font font,
            float y,
            String label,
            String money)
            throws IOException {
        float next = y - 15;
        said.show(stream, font, 10, MARGIN, next, words.in(statement.reader().language(), label));
        said.show(stream, font, 10, PDRectangle.A4.getWidth() - MARGIN - said.width(font, 10, money), next, money);
        return next;
    }

    /** Every financial year the person was paid in, newest first, and the current one. */
    List<String> years(UUID userId, Instant now) {
        var years = new ArrayList<String>(
                jdbc.sql("""
                        select distinct financial_year from payouts.payouts where user_id = :user
                        order by financial_year desc
                        """).param("user", userId).query(String.class).list());
        var current = FinancialYear.of(now).name();
        if (!years.contains(current)) {
            years.addFirst(current);
        }
        return years;
    }
}
