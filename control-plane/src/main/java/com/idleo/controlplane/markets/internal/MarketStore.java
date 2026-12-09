package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.AuditTrail;
import com.idleo.controlplane.identity.Side;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every country's market (ADR 0066), read from the database each time it's asked: one small row by its key, so a country that
 * was just closed takes nobody else anywhere. Every change is one audit row in its transaction.
 */
@Component
class MarketStore implements Markets {

    private final JdbcClient jdbc;
    private final AuditTrail audit;
    private final Readiness readiness;
    private final Clock clock;

    MarketStore(JdbcClient jdbc, AuditTrail audit, Readiness readiness, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.readiness = readiness;
        this.clock = clock;
    }

    record Stored(Market market, @Nullable Instant changedAt, long version) {}

    @Override
    public Market of(String country) {
        return stored(country)
                .map(Stored::market)
                .orElseThrow(() -> new IllegalArgumentException("there's no country " + country));
    }

    @Override
    public List<Market> all() {
        return list().stream().map(Stored::market).toList();
    }

    List<Stored> list() {
        return jdbc.sql("select * from markets.markets order by country")
                .query(MarketStore::stored)
                .list();
    }

    Optional<Stored> stored(String country) {
        return jdbc.sql("select * from markets.markets where country = :country")
                .param("country", country)
                .query(MarketStore::stored)
                .optional();
    }

    /**
     * Opens a country for renting or hosting, as approved.
     *
     * @throws ApiProblem action-refused, saying what's missing, when it isn't ready
     */
    @Transactional
    void open(String country, Side side, String reason, AuditTrail.Actor actor) {
        var missing = readiness.missing(of(country), side);
        if (!missing.isEmpty()) {
            throw ApiProblem.of(Problem.ACTION_REFUSED, String.join(" ", missing));
        }
        set(country, side, true, reason, actor);
    }

    /** Closes it, at once: nobody new signs up, books or lists there. What runs and what's owed carry on. */
    @Transactional
    void close(String country, Side side, String reason, AuditTrail.Actor actor) {
        set(country, side, false, reason, actor);
    }

    private void set(String country, Side side, boolean open, String reason, AuditTrail.Actor actor) {
        var column = side == Side.RENTING ? "renting" : "hosting";
        int changed = jdbc.sql("update markets.markets set " + column + " = :open, changed_at = :now"
                        + " where country = :country and " + column + " <> :open")
                .param("open", open)
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("country", country)
                .update();
        if (changed == 1) {
            audit.record(new AuditTrail.Entry(
                    actor,
                    open ? "market.open" : "market.close",
                    "market",
                    country,
                    reason,
                    Map.of(column, !open),
                    Map.of(column, open)));
        }
    }

    /** What a market uses, as an admin asked to change it. */
    record Settings(
            PaymentBy paymentProvider, PayoutBy payoutProvider, TaxBy taxRules, Locale language, String legalTexts) {}

    /** Changes what a closed country uses, as approved: an open one is closed first, so nobody's terms change under them. */
    @Transactional
    void change(String country, Settings settings, String reason, AuditTrail.Actor actor) {
        var before = of(country);
        if (before.open()) {
            throw ApiProblem.of(
                    Problem.ACTION_REFUSED, "Close the country first: an open one's providers and texts don't change.");
        }
        jdbc.sql("""
                        update markets.markets
                        set payment_provider = :payment, payout_provider = :payout, tax_rules = :tax,
                            language = :language, legal_texts = :texts, changed_at = :now
                        where country = :country
                        """)
                .param("payment", settings.paymentProvider().code())
                .param("payout", settings.payoutProvider().code())
                .param("tax", settings.taxRules().code())
                .param("language", settings.language().toLanguageTag())
                .param("texts", settings.legalTexts())
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("country", country)
                .update();
        audit.record(new AuditTrail.Entry(
                actor,
                "market.change",
                "market",
                country,
                reason,
                described(new Settings(
                        before.paymentProvider(),
                        before.payoutProvider(),
                        before.taxRules(),
                        before.language(),
                        before.legalTexts())),
                described(settings)));
    }

    static Map<String, Object> described(Settings settings) {
        var described = new LinkedHashMap<String, Object>();
        described.put("paymentProvider", settings.paymentProvider().code());
        described.put("payoutProvider", settings.payoutProvider().code());
        described.put("taxRules", settings.taxRules().code());
        described.put("language", settings.language().toLanguageTag());
        described.put("legalTexts", settings.legalTexts());
        return described;
    }

    private static Stored stored(ResultSet rs, int row) throws SQLException {
        var changed = rs.getTimestamp("changed_at");
        return new Stored(
                new Market(
                        rs.getString("country"),
                        rs.getBoolean("renting"),
                        rs.getBoolean("hosting"),
                        Currency.getInstance(rs.getString("currency")),
                        Markets.of(PaymentBy.class, rs.getString("payment_provider")),
                        Markets.of(PayoutBy.class, rs.getString("payout_provider")),
                        Markets.of(TaxBy.class, rs.getString("tax_rules")),
                        Locale.forLanguageTag(rs.getString("language")),
                        rs.getString("legal_texts"),
                        rs.getString("calling_code")),
                changed == null ? null : changed.toInstant(),
                rs.getLong("version"));
    }
}
