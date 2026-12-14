package com.idleo.controlplane.markets.internal;

import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.JobAges;
import com.idleo.controlplane.OneAtATime;
import com.idleo.controlplane.OutsideService;
import com.idleo.controlplane.OutsideServices;
import com.idleo.controlplane.PayeeNames;
import com.idleo.controlplane.SanctionsScreening;
import com.idleo.controlplane.markets.internal.SanctionsFiles.ListName;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The sanctions lists and screening against them (ADR 0066). Once a day each list's official file is read and replaces the
 * last one whole, and everyone we pay is compared with it again. A name matches when all its words are the listed name's,
 * whatever their order, accents and case ({@link Sanctions#key}). A match holds that person's payouts and new hosts until an
 * admin decides, in the inbox; it suspends nobody, and one cleared isn't raised again for the same entry.
 */
@Component
@EnableConfigurationProperties(SanctionsProperties.class)
class SanctionsLists implements SanctionsScreening {

    private static final Logger log = LoggerFactory.getLogger(SanctionsLists.class);

    static final String TASK = "sanctions-lists";
    private static final int BATCH = 500;

    /** A list is read again once it's this old: once a day, at about the same time. */
    static final Duration FRESH_FOR = Duration.ofHours(23);

    private final Map<ListName, URI> urls = new EnumMap<>(ListName.class);
    private final Duration timeout;
    private final JdbcClient jdbc;
    private final JdbcTemplate batches;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final JobAges ages;
    private final OneAtATime oneAtATime;
    private final OutsideService service;
    private final ObjectProvider<PayeeNames> payees;
    private final HttpClient http;

    SanctionsLists(
            SanctionsProperties properties,
            JdbcClient jdbc,
            JdbcTemplate batches,
            PlatformTransactionManager transactionManager,
            IdGenerator ids,
            Clock clock,
            JobAges ages,
            OneAtATime oneAtATime,
            OutsideServices outside,
            ObjectProvider<PayeeNames> payees) {
        put(ListName.OFAC_SDN, properties.ofacUrl());
        put(ListName.UN, properties.unUrl());
        put(ListName.EU, properties.euUrl());
        this.timeout = properties.timeout();
        this.jdbc = jdbc;
        this.batches = batches;
        this.transactions = new TransactionTemplate(transactionManager);
        this.ids = ids;
        this.clock = clock;
        this.ages = ages;
        this.oneAtATime = oneAtATime;
        this.service = outside.service("sanctions-lists", 1);
        this.payees = payees;
        // The publishers hand each file over from storage of theirs, by a redirect.
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        if (!urls.isEmpty()) {
            ages.register(TASK);
        }
    }

    private void put(ListName list, @org.jspecify.annotations.Nullable URI url) {
        if (url != null && !url.toString().isBlank()) {
            urls.put(list, url);
        }
    }

    /**
     * Every list that's a day old, then everyone we pay against them. Looked for every hour, so a list that couldn't be read
     * stays as it was and is tried again soon.
     */
    @Scheduled(
            fixedDelayString = "${markets.sanctions.look-every}",
            initialDelayString = "${markets.sanctions.first-look}")
    void importAll() {
        if (urls.isEmpty()) {
            return;
        }
        oneAtATime.run(TASK, () -> {
            boolean changed = false;
            boolean failed = false;
            for (var list : urls.entrySet()) {
                if (!due(list.getKey())) {
                    continue;
                }
                try {
                    download(list.getKey(), list.getValue());
                    changed = true;
                } catch (IOException | RuntimeException e) {
                    log.warn("{}'s sanctions list couldn't be read: {}", list.getKey().title, e.getMessage());
                    failed = true;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (changed) {
                screenEveryone();
            }
            if (!failed) {
                ages.succeeded(TASK);
            }
        });
    }

    private boolean due(ListName list) {
        return jdbc.sql(
                        "select exists (select 1 from markets.sanctions_imports where list = :list and imported_at > :since)")
                .param("list", list.code)
                .param("since", Timestamp.from(now().minus(FRESH_FOR)))
                .query(Boolean.class)
                .single()
                .equals(false);
    }

    /** Reads a list as it arrives, the whole file within {@code timeout} (OutsideService.send closes it then). */
    private void download(ListName list, URI url) throws IOException, InterruptedException {
        var answer = service.call(
                () -> OutsideService.send(
                        http,
                        HttpRequest.newBuilder(url).timeout(timeout).GET().build(),
                        HttpResponse.BodyHandlers.ofInputStream()),
                read -> read.statusCode() >= 500);
        try (var body = answer.body()) {
            if (answer.statusCode() != 200) {
                throw new IOException("it answered " + answer.statusCode());
            }
            replace(list, body);
        }
    }

    /** Replaces a list with what {@code xml} holds; refused when that's nothing, or less than half of what we had. */
    void replace(ListName list, InputStream xml) {
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        var names = SanctionsFiles.read(list, new DigestInputStream(xml, sha256)).stream()
                .filter(listed -> !Sanctions.key(listed.name()).isEmpty())
                .toList();
        int before = jdbc.sql("select entries from markets.sanctions_imports where list = :list")
                .param("list", list.code)
                .query(Integer.class)
                .optional()
                .orElse(0);
        if (names.isEmpty() || names.size() < before / 2) {
            throw new IllegalStateException(
                    "it has " + names.size() + " names where we had " + before + "; the last one is kept");
        }
        transactions.executeWithoutResult(status -> {
            jdbc.sql("""
                            insert into markets.sanctions_imports (list, entries, sha256, imported_at)
                            values (:list, :entries, :sha256, :now)
                            on conflict (list) do update set entries = excluded.entries, sha256 = excluded.sha256,
                                                             imported_at = excluded.imported_at
                            """)
                    .param("list", list.code)
                    .param("entries", names.size())
                    .param("sha256", HexFormat.of().formatHex(sha256.digest()))
                    .param("now", Timestamp.from(now()))
                    .update();
            jdbc.sql("delete from markets.sanctions_names where list = :list")
                    .param("list", list.code)
                    .update();
            batches.batchUpdate(
                    "insert into markets.sanctions_names (list, entry_ref, name, key, kind) values (?, ?, ?, ?, ?)"
                            + " on conflict do nothing",
                    names,
                    BATCH,
                    (row, listed) -> {
                        row.setString(1, list.code);
                        row.setString(2, listed.entryRef());
                        row.setString(3, listed.name());
                        row.setString(4, Sanctions.key(listed.name()));
                        row.setString(5, listed.person() ? "person" : "organisation");
                    });
        });
        log.info("Read {}'s sanctions list: {} names", list.title, names.size());
    }

    private void screenEveryone() {
        payees.orderedStream().forEach(names -> {
            UUID after = null;
            List<PayeeNames.Payee> page;
            do {
                page = names.after(after, BATCH);
                for (var payee : page) {
                    screen(payee.userId(), payee.name());
                    after = payee.userId();
                }
            } while (page.size() == BATCH);
        });
    }

    @Override
    public void screen(UUID userId, String name) {
        var key = Sanctions.key(name);
        if (key.isEmpty()) {
            return;
        }
        record Found(String list, String ref, String name) {}
        var found = jdbc.sql("select list, entry_ref, name from markets.sanctions_names where key = :key")
                .param("key", key)
                .query((rs, n) -> new Found(rs.getString("list"), rs.getString("entry_ref"), rs.getString("name")))
                .list();
        for (var listed : found) {
            int kept = jdbc.sql("""
                            insert into markets.sanctions_matches
                                (id, user_id, list, entry_ref, listed_name, name_key, state, found_at)
                            values (:id, :userId, :list, :ref, :name, :key, 'open', :now)
                            on conflict (user_id, list, entry_ref, name_key) do nothing
                            """)
                    .param("id", ids.newId())
                    .param("userId", userId)
                    .param("list", listed.list())
                    .param("ref", listed.ref())
                    .param("name", listed.name())
                    .param("key", key)
                    .param("now", Timestamp.from(now()))
                    .update();
            if (kept == 1) {
                log.warn(
                        "Account {} matches entry {} of {}; its payouts wait for an admin",
                        userId,
                        listed.ref(),
                        ListName.titleOf(listed.list()));
            }
        }
    }

    @Override
    public boolean held(UUID userId) {
        return jdbc.sql("""
                        select exists (select 1 from markets.sanctions_matches
                                       where user_id = :userId and state in ('open', 'confirmed'))
                        """).param("userId", userId).query(Boolean.class).single();
    }

    private Instant now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
