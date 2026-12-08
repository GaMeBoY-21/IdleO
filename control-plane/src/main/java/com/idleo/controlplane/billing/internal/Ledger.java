package com.idleo.controlplane.billing.internal;

import com.idleo.controlplane.AccountProfiles;
import com.idleo.controlplane.AfterCommit;
import com.idleo.controlplane.IdGenerator;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.billing.HostEarningsChanged;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The one way money moves (ADR 0014): {@link #post} writes a balanced ledger transaction and updates
 * the wallet caches and credit lots it touches, in the same database transaction. Nothing else writes {@code
 * billing.ledger_entries}, {@code billing.wallets} or {@code billing.credit_lots}; a test fails if anything does.
 *
 * <p>A renter's credit is kept in lots (ADR 0039): every entry on {@code renter_wallet} (free) or {@code
 * renter_purchased} (bought) names its lot, and {@link #draw} takes a charge from them in the spending order: free
 * credit first, the soonest to expire first, then bought credit, the oldest first.
 *
 * <p>A transaction balances in each currency by itself (ADR 0066). One that mixes currencies is refused unless it carries
 * the conversion between them, at a locked quote's rate, through {@code fx_clearing}. A renter's wallet, its lots and its
 * holds are in one currency, their account's.
 *
 * <p>The code checks every transaction before it reaches the database, and the database checks it
 * again: a deferred trigger refuses an unbalanced transaction at commit, triggers refuse any change
 * to an entry, and the wallet table refuses a negative balance.
 *
 * <p>A posting that touches hosts' earnings announces it ({@link HostEarningsChanged}) in the same database
 * transaction, so each host's tray shows today's figure again.
 */
@Component
class Ledger {

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final IdGenerator ids;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final BillingMetrics metrics;
    private final AccountProfiles profiles;

    Ledger(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            IdGenerator ids,
            Clock clock,
            ApplicationEventPublisher events,
            BillingMetrics metrics,
            AccountProfiles profiles) {
        this.profiles = profiles;
        this.metrics = metrics;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.ids = ids;
        this.clock = clock;
        this.events = events;
    }

    /** The outcome of a posting: {@code posted} is false when the transaction was already in the ledger. */
    record Posting(UUID txnId, boolean posted, Instant postedAt) {}

    /**
     * Posts a balanced transaction, joining the caller's database transaction if there is one. Posting
     * a {@code txnId} that's already in the ledger with the same entries changes nothing and returns
     * the first posting; with different entries it's refused.
     *
     * @throws IllegalArgumentException if the transaction isn't balanced or breaks an ownership rule
     * @throws IllegalStateException if it would take a wallet negative, which can only be a bug
     */
    Posting post(LedgerTransaction transaction) {
        validate(transaction);
        return Objects.requireNonNull(transactions.execute(status -> write(transaction)));
    }

    /**
     * Locks the renter's wallet for the rest of the caller's database transaction, creating it at zero
     * if this is their first posting, so checks against the balance can't race. Requires a transaction.
     */
    WalletBalance lockWallet(UUID userId) {
        jdbc.sql("""
                        insert into billing.wallets
                            (user_id, balance_paise, reserved_paise, currency, version, updated_at)
                        select :userId, 0, 0, :currency, 0, :now
                        where not exists (select 1 from billing.wallets where user_id = :userId)
                        on conflict (user_id) do nothing
                        """)
                .param("userId", userId)
                .param("currency", profiles.of(userId).currencyCode())
                .param("now", Timestamp.from(now()))
                .update();
        return jdbc.sql("""
                        select balance_paise, reserved_paise, currency from billing.wallets
                        where user_id = :userId
                        for update
                        """)
                .param("userId", userId)
                .query((rs, n) -> new WalletBalance(
                        userId,
                        Money.of(rs.getLong("balance_paise"), rs.getString("currency")),
                        Money.of(rs.getLong("reserved_paise"), rs.getString("currency"))))
                .single();
    }

    /**
     * Moves the wallet's reserved amount by {@code change}, for {@code CreditReservationService} only.
     * The caller holds the wallet's lock ({@link #lockWallet}); the database refuses a reservation below
     * zero or above the balance.
     */
    void adjustReserved(UUID userId, Money change) {
        jdbc.sql("""
                        update billing.wallets
                        set reserved_paise = reserved_paise + :change, version = version + 1, updated_at = :now
                        where user_id = :userId and currency = :currency
                        """)
                .param("change", change.minorUnits())
                .param("now", Timestamp.from(now()))
                .param("userId", userId)
                .param("currency", change.currencyCode())
                .update();
    }

    /**
     * The renter's account moved to another currency: an empty wallet moves with it. A wallet that holds or reserves
     * anything stays as it is, and {@link AccountCurrencyUse} refuses the move before it gets here. Requires a transaction.
     */
    void changeCurrency(UUID userId, Currency currency) {
        jdbc.sql("""
                        update billing.wallets set currency = :currency, version = version + 1, updated_at = :now
                        where user_id = :userId and balance_paise = 0 and reserved_paise = 0
                        """)
                .param("currency", currency.getCurrencyCode())
                .param("now", Timestamp.from(now()))
                .param("userId", userId)
                .update();
    }

    static void validate(LedgerTransaction transaction) {
        var entries = transaction.entries();
        if (entries.size() < 2) {
            throw new IllegalArgumentException("a ledger transaction needs at least two entries");
        }
        if (transaction.refType().isBlank()) {
            throw new IllegalArgumentException("a ledger transaction needs a ref_type");
        }
        // Debits less credits, in each currency.
        var nets = new TreeMap<String, Money>();
        var clearing = new TreeMap<String, Money>();
        var keys = new HashSet<List<Object>>();
        for (var entry : entries) {
            if (!entry.amount().isPositive()) {
                throw new IllegalArgumentException("every entry needs an amount above zero");
            }
            if (entry.account().owned != (entry.ownerId() != null)) {
                throw new IllegalArgumentException(
                        entry.account().dbValue + (entry.account().owned ? " needs an owner" : " can't have an owner"));
            }
            if (entry.account().isRenterCredit() && entry.lotId() == null) {
                throw new IllegalArgumentException(entry.account().dbValue + " needs the lot it draws from or adds to");
            }
            if (!entry.account().lotted() && entry.lotId() != null) {
                throw new IllegalArgumentException(entry.account().dbValue + " has no lots");
            }
            if (!keys.add(Arrays.asList(
                    entry.account(),
                    entry.ownerId(),
                    entry.lotId(),
                    entry.amount().currency()))) {
                throw new IllegalArgumentException(
                        "an account, owner, lot and currency appears twice in one transaction");
            }
            var code = entry.amount().currencyCode();
            nets.merge(code, entry.signedForCreditAccount().negate(), Money::plus);
            if (entry.account() == Account.FX_CLEARING) {
                clearing.merge(code, entry.signedForCreditAccount(), Money::plus);
            }
        }
        for (var net : nets.values()) {
            if (!net.isZero()) {
                throw new IllegalArgumentException("unbalanced: debits less credits is " + net);
            }
        }
        if (nets.size() > 1 && transaction.conversions().isEmpty()) {
            throw new IllegalArgumentException("mixes " + nets.keySet() + " without a conversion");
        }
        // Exactly what the conversions say went through fx_clearing, and nothing else.
        var converted = new TreeMap<String, Money>();
        for (var conversion : transaction.conversions()) {
            if (!conversion.credited().isPositive() || !conversion.debited().isPositive()) {
                throw new IllegalArgumentException("a conversion turns more than zero into more than zero");
            }
            if (conversion.credited().currency().equals(conversion.debited().currency())) {
                throw new IllegalArgumentException("a conversion is between two currencies");
            }
            converted.merge(conversion.credited().currencyCode(), conversion.credited(), Money::plus);
            converted.merge(
                    conversion.debited().currencyCode(), conversion.debited().negate(), Money::plus);
        }
        converted.values().removeIf(Money::isZero);
        if (!clearing.equals(converted)) {
            throw new IllegalArgumentException(
                    "fx_clearing moves " + clearing.values() + ", but the conversions say " + converted.values());
        }
    }

    private Posting write(LedgerTransaction transaction) {
        // Lock every renter wallet involved, in a fixed order, so concurrent postings for a renter take
        // turns and can't deadlock each other.
        var walletChanges = new TreeMap<UUID, Money>();
        for (var entry : transaction.entries()) {
            // An owner-less renter entry never gets here past validate(); if it did, the database's
            // ownership check refuses it rather than this map failing first.
            if (entry.account().isRenterCredit() && entry.ownerId() != null) {
                walletChanges.merge(entry.ownerId(), entry.signedForCreditAccount(), Money::plus);
            }
        }
        var wallets = new ArrayList<WalletBalance>();
        for (var userId : walletChanges.keySet()) {
            wallets.add(lockWallet(userId));
        }

        var now = now();
        int inserted = 0;
        for (var entry : transaction.entries()) {
            inserted += jdbc.sql("""
                            insert into billing.ledger_entries
                                (id, txn_id, account, owner_id, amount_paise, direction, ref_type, ref_id, created_at,
                                 lot_id, currency)
                            values (:id, :txnId, :account, :ownerId, :amount, :direction, :refType, :refId, :now,
                                    :lotId, :currency)
                            on conflict on constraint ledger_entries_txn_account_owner_lot_key do nothing
                            """)
                    .param("id", ids.newId())
                    .param("txnId", transaction.txnId())
                    .param("account", entry.account().dbValue)
                    .param("ownerId", entry.ownerId())
                    .param("amount", entry.amount().minorUnits())
                    .param("direction", entry.direction().dbValue)
                    .param("refType", transaction.refType())
                    .param("refId", transaction.refId())
                    .param("now", Timestamp.from(now))
                    .param("lotId", entry.lotId())
                    .param("currency", entry.amount().currencyCode())
                    .update();
        }
        if (inserted == 0) {
            return alreadyPosted(transaction);
        }
        if (inserted != transaction.entries().size()) {
            throw new IllegalStateException(
                    "ledger transaction " + transaction.txnId() + " is already posted with different entries");
        }

        for (var conversion : transaction.conversions()) {
            jdbc.sql("""
                            insert into billing.fx_conversions
                                (txn_id, quote_id, settlement_id, credited_currency, credited_minor, debited_currency, debited_minor,
                                 created_at)
                            values (:txnId, :quoteId, :settlementId, :creditedCurrency, :credited, :debitedCurrency, :debited, :now)
                            """)
                    .param("txnId", transaction.txnId())
                    .param("quoteId", conversion.quoteId())
                    .param("settlementId", conversion.settlementId())
                    .param("creditedCurrency", conversion.credited().currencyCode())
                    .param("credited", conversion.credited().minorUnits())
                    .param("debitedCurrency", conversion.debited().currencyCode())
                    .param("debited", conversion.debited().minorUnits())
                    .param("now", Timestamp.from(now))
                    .update();
        }

        for (var wallet : wallets) {
            var change = walletChanges.get(wallet.userId());
            var balance = wallet.balance().plus(change);
            if (balance.isNegative() || wallet.reserved().isGreaterThan(balance)) {
                throw new IllegalStateException("posting " + transaction.txnId() + " would take wallet "
                        + wallet.userId() + " below zero or below its reservation: a bug");
            }
            jdbc.sql("""
                            update billing.wallets
                            set balance_paise = balance_paise + :change, version = version + 1, updated_at = :now
                            where user_id = :userId
                            """)
                    .param("change", change.minorUnits())
                    .param("now", Timestamp.from(now))
                    .param("userId", wallet.userId())
                    .update();
        }
        for (var entry : transaction.entries()) {
            if (entry.account().isRenterCredit()) {
                moveLot(transaction.txnId(), entry);
            }
        }
        var hosts = transaction.entries().stream()
                .filter(entry -> entry.account() == Account.HOST_PAYABLE)
                .map(LedgerEntry::ownerId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (!hosts.isEmpty()) {
            events.publishEvent(new HostEarningsChanged(hosts));
        }
        AfterCommit.run(() -> metrics.posted(transaction));
        return new Posting(transaction.txnId(), true, now);
    }

    /** The unique key said this txn_id is in: it must be the same transaction, and nothing changes. */
    private Posting alreadyPosted(LedgerTransaction transaction) {
        record Stored(
                Account account,
                UUID ownerId,
                UUID lotId,
                Money amount,
                Direction direction,
                String refType,
                UUID refId,
                Instant createdAt) {}
        var stored = jdbc.sql("""
                        select account, owner_id, lot_id, amount_paise, currency, direction, ref_type, ref_id, created_at
                        from billing.ledger_entries where txn_id = :txnId
                        """)
                .param("txnId", transaction.txnId())
                .query((rs, n) -> new Stored(
                        Account.fromDb(rs.getString("account")),
                        rs.getObject("owner_id", UUID.class),
                        rs.getObject("lot_id", UUID.class),
                        Money.of(rs.getLong("amount_paise"), rs.getString("currency")),
                        Direction.fromDb(rs.getString("direction")),
                        rs.getString("ref_type"),
                        rs.getObject("ref_id", UUID.class),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
        var expected = new HashSet<List<Object>>();
        for (var entry : transaction.entries()) {
            expected.add(
                    Arrays.asList(entry.account(), entry.ownerId(), entry.lotId(), entry.amount(), entry.direction()));
        }
        var actual = new HashSet<List<Object>>();
        for (var entry : stored) {
            actual.add(
                    Arrays.asList(entry.account(), entry.ownerId(), entry.lotId(), entry.amount(), entry.direction()));
        }
        boolean sameRef = stored.stream()
                .allMatch(entry -> entry.refType().equals(transaction.refType())
                        && entry.refId().equals(transaction.refId()));
        if (!expected.equals(actual) || !sameRef) {
            throw new IllegalStateException(
                    "ledger transaction " + transaction.txnId() + " is already posted with different entries");
        }
        return new Posting(transaction.txnId(), false, stored.getFirst().createdAt());
    }

    /**
     * Opens a lot of credit for {@code userId}, with nothing in it yet: the posting that credits it fills it. A lot is
     * one per source (a grant, a payment, a give-back), so opening it again returns the same lot. Requires a
     * transaction.
     */
    CreditLot openLot(
            UUID userId,
            CreditLot.Kind kind,
            String sourceType,
            UUID sourceId,
            Money amount,
            @Nullable Instant expiresAt) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("a lot holds more than zero");
        }
        if (kind == CreditLot.Kind.PURCHASED && expiresAt != null) {
            throw new IllegalArgumentException("bought credit never expires");
        }
        jdbc.sql("""
                        insert into billing.credit_lots
                            (id, user_id, kind, source_type, source_id, amount_paise, remaining_paise, currency,
                             expires_at, created_at)
                        values (:id, :userId, :kind, :sourceType, :sourceId, :amount, 0, :currency, :expiresAt, :now)
                        on conflict (source_type, source_id) do nothing
                        """)
                .param("id", ids.newId())
                .param("userId", userId)
                .param("kind", kind.dbValue)
                .param("sourceType", sourceType)
                .param("sourceId", sourceId)
                .param("amount", amount.minorUnits())
                .param("currency", amount.currencyCode())
                .param("expiresAt", expiresAt == null ? null : Timestamp.from(expiresAt))
                .param("now", Timestamp.from(now()))
                .update();
        var lot = lotOf(sourceType, sourceId).orElseThrow();
        if (!lot.userId().equals(userId) || lot.kind() != kind || !lot.amount().equals(amount)) {
            throw new IllegalStateException("the lot for " + sourceType + " " + sourceId + " is another one");
        }
        return lot;
    }

    /** The lot opened for a source, if there is one. */
    java.util.Optional<CreditLot> lotOf(String sourceType, UUID sourceId) {
        return jdbc.sql("select * from billing.credit_lots where source_type = :sourceType and source_id = :sourceId")
                .param("sourceType", sourceType)
                .param("sourceId", sourceId)
                .query(Ledger::lot)
                .optional();
    }

    /** A lot, by id. */
    CreditLot lot(UUID lotId) {
        return jdbc.sql("select * from billing.credit_lots where id = :id")
                .param("id", lotId)
                .query(Ledger::lot)
                .single();
    }

    /**
     * The renter's lots with credit left, in the order credit is spent (ADR 0039): free first, the soonest to expire
     * first and the ones that never expire last, then bought, the oldest first.
     */
    List<CreditLot> spendable(UUID userId) {
        var lots = new ArrayList<>(
                jdbc.sql("""
                        select * from billing.credit_lots where user_id = :userId and remaining_paise > 0
                        """).param("userId", userId).query(Ledger::lot).list());
        lots.sort(SPENDING_ORDER);
        return lots;
    }

    static final Comparator<CreditLot> SPENDING_ORDER = Comparator.comparing(
                    (CreditLot lot) -> lot.kind().ordinal())
            .thenComparing(CreditLot::expiresAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(CreditLot::createdAt)
            .thenComparing(CreditLot::id);

    /**
     * The debits that take {@code amount} from the renter's credit, lot by lot in the spending order. The caller holds
     * the wallet's lock and posts them in the same transaction.
     *
     * @throws IllegalStateException if the lots hold less than {@code amount}: the hold should have prevented it, so a
     *     bug
     */
    List<LedgerEntry> draw(UUID userId, Money amount) {
        return drawFrom(userId, spendable(userId), amount);
    }

    /** The same, from the given lots only, in their order. */
    static List<LedgerEntry> drawFrom(UUID userId, List<CreditLot> lots, Money amount) {
        var entries = new ArrayList<LedgerEntry>();
        var left = amount;
        for (var lot : lots) {
            if (!left.isPositive()) {
                break;
            }
            var take = lot.remaining().isGreaterThan(left) ? left : lot.remaining();
            if (take.isPositive()) {
                entries.add(LedgerEntry.debitLot(lot.account(), userId, take, lot.id()));
                left = left.minus(take);
            }
        }
        if (left.isPositive()) {
            throw new IllegalStateException(
                    "the credit lots of " + userId + " hold " + left + " less than a posting draws from them: a bug");
        }
        return entries;
    }

    /**
     * What postings caused by {@code refId} (of the given kinds) have taken from each of the renter's lots, net of what
     * they gave back: a session's draws, for giving lost time back to the lots it came from.
     */
    java.util.LinkedHashMap<UUID, Money> drawnBy(UUID userId, UUID refId, List<String> refTypes) {
        var drawn = new java.util.LinkedHashMap<UUID, Money>();
        jdbc.sql("""
                        select lot_id, currency,
                               sum(case direction when 'debit' then amount_paise else -amount_paise end) as net
                        from billing.ledger_entries
                        where owner_id = :userId and ref_id = :refId and ref_type in (:refTypes)
                          and account in ('renter_wallet', 'renter_purchased') and lot_id is not null
                        group by lot_id, currency
                        """)
                .param("userId", userId)
                .param("refId", refId)
                .param("refTypes", refTypes)
                .query((rs, n) -> {
                    long net = rs.getLong("net");
                    if (net > 0) {
                        drawn.put(rs.getObject("lot_id", UUID.class), Money.of(net, rs.getString("currency")));
                    }
                    return null;
                })
                .list();
        return drawn;
    }

    /** Moves a lot's cache with one of its entries; the database refuses a lot below zero or above what it started at. */
    private void moveLot(UUID txnId, LedgerEntry entry) {
        int moved = jdbc.sql("""
                        update billing.credit_lots set remaining_paise = remaining_paise + :change
                        where id = :lotId and user_id = :userId and kind = :kind and currency = :currency
                          and remaining_paise + :change >= 0 and remaining_paise + :change <= amount_paise
                        """)
                .param("change", entry.signedForCreditAccount().minorUnits())
                .param("lotId", entry.lotId())
                .param("userId", entry.ownerId())
                .param("currency", entry.amount().currencyCode())
                .param("kind", entry.account() == Account.RENTER_WALLET ? "free" : "purchased")
                .update();
        if (moved != 1) {
            throw new IllegalStateException("posting " + txnId + " would take lot " + entry.lotId()
                    + " below zero, above what it started at, or isn't the renter's " + entry.account().dbValue
                    + " lot: a bug");
        }
    }

    private static CreditLot lot(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        var expires = rs.getTimestamp("expires_at");
        return new CreditLot(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                CreditLot.Kind.fromDb(rs.getString("kind")),
                rs.getString("source_type"),
                rs.getObject("source_id", UUID.class),
                Money.of(rs.getLong("amount_paise"), rs.getString("currency")),
                Money.of(rs.getLong("remaining_paise"), rs.getString("currency")),
                expires == null ? null : expires.toInstant(),
                rs.getTimestamp("created_at").toInstant());
    }

    /** Now, to the microsecond PostgreSQL stores, so a returned time equals the stored one on every OS. */
    private Instant now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    }
}
