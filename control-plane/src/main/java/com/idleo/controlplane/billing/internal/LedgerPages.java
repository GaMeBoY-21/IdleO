package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.ApiProblem;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * One owner's ledger entries, newest first, a page at a time (ADR 0014): a renter's wallet or a host's payable.
 * Read-only, and only ever the one owner's entries.
 */
@Component
class LedgerPages {

    static final int DEFAULT_PAGE = 20;
    static final int MAX_PAGE = 50;

    private final JdbcClient jdbc;

    LedgerPages(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record HistoryReference(String type, UUID id) {}

    /**
     * One movement of money. {@code boughtPaise}, for a renter, is the part of it that was bought credit (ADR 0039):
     * the rest was free credit; null for a host's earnings.
     */
    record HistoryEntry(
            UUID id,
            long amountPaise,
            String direction,
            String kind,
            HistoryReference reference,
            Instant createdAt,
            @Nullable Long boughtPaise) {}

    record HistoryPage(List<HistoryEntry> entries, @Nullable String nextCursor) {}

    /**
     * A page of the owner's entries in {@code account}. {@code cursor} is the previous page's {@code nextCursor},
     * opaque to clients; {@code kind} names each entry's reference type in plain words.
     */
    HistoryPage page(Account account, UUID ownerId, @Nullable String cursor, int limit, UnaryOperator<String> kind) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw ApiProblem.invalid("limit", "must be from 1 to " + MAX_PAGE + ".");
        }
        var after = cursor == null ? null : Cursor.decode(cursor);
        var sql = """
                select id, amount_paise, direction, ref_type, ref_id, created_at
                from billing.ledger_entries
                where account = :account and owner_id = :ownerId
                """
                + (after == null ? "" : "and (created_at, id) < (:afterTime, :afterId)\n")
                + "order by created_at desc, id desc limit :limit";
        var statement = jdbc.sql(sql)
                .param("account", account.dbValue)
                .param("ownerId", ownerId)
                .param("limit", limit + 1);
        if (after != null) {
            statement = statement
                    .param("afterTime", Timestamp.from(after.createdAt()))
                    .param("afterId", after.id());
        }
        var rows = statement
                .query((rs, n) -> new HistoryEntry(
                        rs.getObject("id", UUID.class),
                        rs.getLong("amount_paise"),
                        rs.getString("direction"),
                        kind.apply(rs.getString("ref_type")),
                        new HistoryReference(rs.getString("ref_type"), rs.getObject("ref_id", UUID.class)),
                        rs.getTimestamp("created_at").toInstant(),
                        null))
                .list();
        return paged(rows, limit);
    }

    /**
     * A page of a renter's credit history: one row a ledger transaction across their free and bought credit, however
     * many lots it touched (ADR 0039), with the part that was bought credit. A transaction that moved credit between
     * lots and left the total as it was (the move into lots, V49) isn't shown.
     *
     * <p>Read from the newest entries back, never the whole history: a transaction's entries all have its one time, so the
     * entries back to some time (with every one at that time) are whole transactions. If those hold fewer than a page, for
     * what touched many lots or isn't shown, more are read.
     */
    HistoryPage renterPage(UUID ownerId, @Nullable String cursor, int limit, UnaryOperator<String> kind) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw ApiProblem.invalid("limit", "must be from 1 to " + MAX_PAGE + ".");
        }
        var after = cursor == null ? null : Cursor.decode(cursor);
        for (int entries = 4 * (limit + 1); ; entries *= 8) {
            var read = renterRows(ownerId, after, limit, entries, kind);
            if (read.rows().size() > limit || read.entries() < entries) {
                return paged(read.rows(), limit);
            }
        }
    }

    /** Transactions from the {@code newest} entries after the cursor, and how many entries those were. */
    private record RenterRows(List<HistoryEntry> rows, long entries) {}

    private RenterRows renterRows(
            UUID ownerId, @Nullable Cursor after, int limit, int newest, UnaryOperator<String> kind) {
        var sql = """
                with newest as materialized (
                    select txn_id, created_at, ref_type, ref_id, account,
                           case direction when 'credit' then amount_paise else -amount_paise end as amount
                    from billing.ledger_entries
                    where owner_id = :ownerId and account in ('renter_wallet', 'renter_purchased')
                    %s
                    order by created_at desc fetch first :newest rows with ties
                ), history as (
                    select txn_id as id, min(created_at) as created_at, min(ref_type) as ref_type,
                           (array_agg(ref_id))[1] as ref_id, sum(amount) as net,
                           sum(amount) filter (where account = 'renter_purchased') as bought
                    from newest group by txn_id having sum(amount) <> 0
                )
                select (select count(*) from newest) as entries, page.*
                from (select 1) one left join (select * from history %s) page on true
                order by created_at desc nulls last, id desc limit :limit
                """.formatted(
                        after == null ? "" : "and created_at <= :afterTime",
                        after == null ? "" : "where (created_at, id) < (:afterTime, :afterId)");
        var statement =
                jdbc.sql(sql).param("ownerId", ownerId).param("newest", newest).param("limit", limit + 1);
        if (after != null) {
            statement = statement
                    .param("afterTime", Timestamp.from(after.createdAt()))
                    .param("afterId", after.id());
        }
        var entries = new long[1];
        var rows = new ArrayList<HistoryEntry>();
        statement.query(rs -> {
            entries[0] = rs.getLong("entries");
            var id = rs.getObject("id", UUID.class);
            if (id == null) {
                return;
            }
            long net = rs.getLong("net");
            rows.add(new HistoryEntry(
                    id,
                    Math.abs(net),
                    net > 0 ? "credit" : "debit",
                    kind.apply(rs.getString("ref_type")),
                    new HistoryReference(rs.getString("ref_type"), rs.getObject("ref_id", UUID.class)),
                    rs.getTimestamp("created_at").toInstant(),
                    Math.abs(rs.getLong("bought"))));
        });
        return new RenterRows(rows, entries[0]);
    }

    private static HistoryPage paged(List<HistoryEntry> rows, int limit) {
        if (rows.size() <= limit) {
            return new HistoryPage(rows, null);
        }
        var page = rows.subList(0, limit);
        var last = page.getLast();
        return new HistoryPage(List.copyOf(page), new Cursor(last.createdAt(), last.id()).encode());
    }

    /** A position in the history: the last entry's time and id, base64url-encoded. */
    record Cursor(Instant createdAt, UUID id) {

        String encode() {
            var raw = createdAt.getEpochSecond() + "." + createdAt.getNano() + ":" + id;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String cursor) {
            try {
                var raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                var colon = raw.indexOf(':');
                var dot = raw.indexOf('.');
                var instant = Instant.ofEpochSecond(
                        Long.parseLong(raw.substring(0, dot)), Long.parseLong(raw.substring(dot + 1, colon)));
                return new Cursor(instant, UUID.fromString(raw.substring(colon + 1)));
            } catch (RuntimeException e) {
                throw ApiProblem.invalid("cursor", "isn't a cursor this API gave out.");
            }
        }
    }
}
