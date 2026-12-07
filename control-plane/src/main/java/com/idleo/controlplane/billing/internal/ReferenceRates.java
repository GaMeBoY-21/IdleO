package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.ExchangeRates;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.JobAges;
import com.idleo.controlplane.MarketRequirement;
import com.idleo.controlplane.Markets;
import com.idleo.controlplane.OutsideService;
import com.idleo.controlplane.OutsideServices;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The European Central Bank's reference rates (ADR 0066), published once each working day at
 * https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml: how much of each currency one euro is. Each day's set is kept
 * for good, since conversions point at it. A quote is a set with our margin, for one currency; the same three are one quote,
 * whoever asks.
 */
@Component
@EnableConfigurationProperties(ExchangeRateProperties.class)
class ReferenceRates implements ExchangeRates, MarketRequirement {

    private static final Logger log = LoggerFactory.getLogger(ReferenceRates.class);

    static final String TASK = "exchange-rates";
    static final String ECB = "European Central Bank";

    /** A set of rates of about thirty currencies is 2 KB. */
    private static final int LARGEST_FILE = 1_000_000;

    private final ExchangeRateProperties properties;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final JobAges ages;
    private final OutsideService service;
    private final HttpClient http;

    /** Quotes never change, so one read is kept. */
    private final Map<UUID, Quote> quotes = new ConcurrentHashMap<>();

    ReferenceRates(
            ExchangeRateProperties properties,
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            IdGenerator ids,
            Clock clock,
            JobAges ages,
            OutsideServices outside) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.ids = ids;
        this.clock = clock;
        this.ages = ages;
        this.service = outside.service("ecb", 1);
        this.http = HttpClient.newBuilder().connectTimeout(properties.timeout()).build();
        if (properties.url() != null) {
            ages.register(TASK);
        }
    }

    /** Each day's rates, looked for often: the bank publishes around 16:00 in Frankfurt, and a missed look costs little. */
    @Scheduled(fixedDelayString = "${billing.exchange-rates.look-every}")
    void fetch() {
        var url = properties.url();
        if (url == null || url.toString().isBlank()) {
            return;
        }
        try {
            var published = parse(download(url));
            keep(ECB, published.asOf(), published.perEur());
            ages.succeeded(TASK);
        } catch (RuntimeException e) {
            log.warn("The European Central Bank's rates couldn't be read: {}", e.getMessage());
        }
    }

    private byte[] download(URI url) {
        try {
            var answer = service.call(
                    () -> http.send(
                            HttpRequest.newBuilder(url)
                                    .timeout(properties.timeout())
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofInputStream()),
                    read -> read.statusCode() >= 500);
            try (var body = answer.body()) {
                var bytes = body.readNBytes(LARGEST_FILE + 1);
                if (answer.statusCode() != 200 || bytes.length > LARGEST_FILE) {
                    throw new IllegalStateException(
                            "answered " + answer.statusCode() + " with " + bytes.length + " bytes");
                }
                return bytes;
            }
        } catch (IOException e) {
            throw new IllegalStateException("it can't be reached: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    /** A day's rates, in whole units of each currency to the euro, as the bank publishes them. */
    record Published(LocalDate asOf, Map<String, BigDecimal> perEur) {}

    /** {@code <Cube time='2026-12-04'><Cube currency='USD' rate='1.0843'/>…}: nothing else in the file is read. */
    static Published parse(byte[] xml) {
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        LocalDate asOf = null;
        var rates = new TreeMap<String, BigDecimal>();
        try {
            var reader = factory.createXMLStreamReader(new ByteArrayInputStream(xml), StandardCharsets.UTF_8.name());
            while (reader.hasNext()) {
                if (reader.next() != XMLStreamConstants.START_ELEMENT
                        || !reader.getLocalName().equals("Cube")) {
                    continue;
                }
                var time = reader.getAttributeValue(null, "time");
                if (time != null) {
                    asOf = LocalDate.parse(time);
                }
                var currency = reader.getAttributeValue(null, "currency");
                if (currency != null) {
                    rates.put(currency, new BigDecimal(reader.getAttributeValue(null, "rate")));
                }
            }
        } catch (XMLStreamException | RuntimeException e) {
            throw new IllegalStateException("the file isn't the bank's rates: " + e.getMessage(), e);
        }
        if (asOf == null || rates.isEmpty()) {
            throw new IllegalStateException("the file has no day or no rates in it");
        }
        return new Published(asOf, rates);
    }

    /** Keeps a day's rates from {@code source}, once; a day already kept stays as it is. A currency the JDK doesn't know is left out. */
    void keep(String source, LocalDate asOf, Map<String, BigDecimal> perEur) {
        transactions.executeWithoutResult(status -> {
            var id = ids.newId();
            int kept = jdbc.sql("""
                            insert into billing.fx_rate_sets (id, source, as_of, fetched_at)
                            values (:id, :source, :asOf, :now) on conflict (source, as_of) do nothing
                            """)
                    .param("id", id)
                    .param("source", source)
                    .param("asOf", asOf)
                    .param("now", Timestamp.from(now()))
                    .update();
            if (kept == 0) {
                return;
            }
            var all = new TreeMap<>(perEur);
            all.put("EUR", BigDecimal.ONE);
            all.forEach((code, rate) -> {
                int digits;
                try {
                    digits = Currency.getInstance(code).getDefaultFractionDigits();
                } catch (IllegalArgumentException unknown) {
                    return;
                }
                if (digits < 0 || rate.signum() <= 0) {
                    return;
                }
                jdbc.sql("""
                                insert into billing.fx_rates (set_id, currency, minor_per_eur)
                                values (:setId, :currency, :rate)
                                """)
                        .param("setId", id)
                        .param("currency", code)
                        .param("rate", rate.movePointRight(digits))
                        .update();
            });
            log.info("Kept {}'s rates of {}: {} currencies", source, asOf, all.size());
        });
    }

    /** Nobody in a country books across currencies, and no INR limit applies to them, without a rate for their currency. */
    @Override
    public Optional<String> missing(Markets.Market market, boolean hosting) {
        return current(market.currency()).covers(com.idleo.controlplane.Paise.INR)
                ? Optional.empty()
                : Optional.of(
                        "There's no exchange rate for " + market.currency().getCurrencyCode() + ".");
    }

    @Override
    public Quote current(Currency currency) {
        record Newest(UUID id, LocalDate asOf) {}
        var newest = jdbc.sql("select id, as_of from billing.fx_rate_sets order by as_of desc, fetched_at desc limit 1")
                .query((rs, n) -> new Newest(rs.getObject("id", UUID.class), rs.getObject("as_of", LocalDate.class)))
                .optional();
        var oldest = LocalDate.ofInstant(clock.instant().minus(properties.staleAfter()), ZoneOffset.UTC);
        if (newest.isEmpty() || newest.get().asOf().isBefore(oldest)) {
            return new Quote(null, currency, properties.marginBasisPoints(), null, null, Map.of());
        }
        var id = id(newest.get().id(), currency);
        return quote(id).orElseGet(() -> {
            jdbc.sql("""
                            insert into billing.fx_quotes (id, set_id, currency, margin_basis_points, created_at)
                            values (:id, :setId, :currency, :margin, :now) on conflict do nothing
                            """)
                    .param("id", id)
                    .param("setId", newest.get().id())
                    .param("currency", currency.getCurrencyCode())
                    .param("margin", properties.marginBasisPoints())
                    .param("now", Timestamp.from(now()))
                    .update();
            return quote(id).orElseThrow();
        });
    }

    /** One quote a set, currency and margin: its id says which. */
    private UUID id(UUID setId, Currency currency) {
        return UUID.nameUUIDFromBytes(
                ("fx-quote:" + setId + ":" + currency.getCurrencyCode() + ":" + properties.marginBasisPoints())
                        .getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Optional<Quote> quote(UUID id) {
        var held = quotes.get(id);
        if (held != null) {
            return Optional.of(held);
        }
        var rates = new HashMap<String, BigDecimal>();
        var read = jdbc.sql("""
                        select q.currency, q.margin_basis_points, s.as_of, s.source, r.currency as rate_of, r.minor_per_eur
                        from billing.fx_quotes q
                        join billing.fx_rate_sets s on s.id = q.set_id
                        join billing.fx_rates r on r.set_id = q.set_id
                        where q.id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> {
                    rates.put(rs.getString("rate_of"), rs.getBigDecimal("minor_per_eur"));
                    return new Quote(
                            id,
                            Currency.getInstance(rs.getString("currency")),
                            rs.getInt("margin_basis_points"),
                            rs.getObject("as_of", LocalDate.class),
                            rs.getString("source"),
                            Map.of());
                })
                .list();
        if (read.isEmpty()) {
            return Optional.empty();
        }
        var first = read.getFirst();
        var quote = new Quote(id, first.currency(), first.marginBasisPoints(), first.asOf(), first.source(), rates);
        quotes.put(id, quote);
        return Optional.of(quote);
    }

    private Instant now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
