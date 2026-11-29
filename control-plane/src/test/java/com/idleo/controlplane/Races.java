package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The money races: {@value #AT_ONCE} of the same request let go at the same moment, on every path that moves money. Each
 * is a test tagged {@value #TAG}, left out of the run on every push and run every night ({@code races.yml}).
 */
public final class Races {

    public static final String TAG = "race";
    public static final int AT_ONCE = 50;

    private Races() {}

    /** {@code call} {@value #AT_ONCE} times at once; each one's answer, or what it threw, in no particular order. */
    public static <T> List<Outcome<T>> atOnce(Callable<T> call) throws InterruptedException {
        return atOnce(AT_ONCE, n -> call.call());
    }

    /** {@code count} calls at once, the {@code n}th given its number. */
    public static <T> List<Outcome<T>> atOnce(int count, Numbered<T> call) throws InterruptedException {
        var ready = new CountDownLatch(count);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<Future<T>>();
        try (var pool = Executors.newFixedThreadPool(count)) {
            for (int i = 0; i < count; i++) {
                int n = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return call.call(n);
                }));
            }
            ready.await();
            go.countDown();
        }
        var outcomes = new ArrayList<Outcome<T>>();
        for (var future : futures) {
            try {
                outcomes.add(new Outcome<>(future.get(), null));
            } catch (java.util.concurrent.ExecutionException e) {
                outcomes.add(new Outcome<>(null, e.getCause()));
            }
        }
        return outcomes;
    }

    /** A call that's told which of the racers it is. */
    @FunctionalInterface
    public interface Numbered<T> {
        T call(int n) throws Exception;
    }

    /** One racer's answer, or what it threw. */
    public record Outcome<T>(T value, Throwable thrown) {}

    /**
     * After a race, the ledger as the database must always hold it: every transaction balanced, and no wallet below
     * zero or holding more than it has.
     */
    public static void ledgerHolds(JdbcTemplate jdbc) {
        List<UUID> unbalanced = jdbc.queryForList("""
                select txn_id from billing.ledger_entries group by txn_id
                having sum(case direction when 'debit' then amount_paise else -amount_paise end) <> 0
                """, UUID.class);
        assertThat(unbalanced).as("unbalanced transactions").isEmpty();
        assertThat(jdbc.queryForObject("""
                        select count(*) from billing.wallets
                        where balance_paise < 0 or reserved_paise < 0 or reserved_paise > balance_paise
                        """, Integer.class))
                .as("wallets below zero or holding more than they have")
                .isZero();
    }
}
