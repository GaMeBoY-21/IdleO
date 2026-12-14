# 0074. Migrations hold no lock for long, and the database's health pages

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

A release's migrations run in the chart's migration Job before its canary, while the release before serves on (ADR 0046). Flyway runs each migration in one transaction, and a lock a statement takes stays until that transaction commits. Two things turn that into an outage on a table people use:

- **Waiting.** A statement that needs a strong lock (any `ALTER TABLE`) queues behind whatever holds a weaker one, a long report or a transaction left open. Every statement on that table after it queues behind *it*, even plain reads. Nothing limited the wait.
- **Holding.** Some statements read or rewrite the whole table once they have their lock: an index built without `CONCURRENTLY`, a foreign key or check validated as it's added, `SET NOT NULL`, a column type change, a column added with a volatile default, an `UPDATE` or `DELETE` of many rows. On a big table that's minutes of refused writes.

Of the 60 migrations since V62, 29 do one of these on a table that was already there. They were harmless only because every table is still small before launch.

The database also had no meter for the things that cause either: connections, lock queues, long transactions, transaction-ID age and dead rows. Its alerts covered the standby, archiving, backups, failover and the pooler (ops/alerts/database.yaml).

## Decision

**Flyway waits at most a second for any lock** (`spring.flyway.init-sqls: set lock_timeout = '1s'`). A migration that can't get its lock fails and rolls back, the Job tries again (eight times, backing off), and the release before serves meanwhile. Writes never queue behind a migration that's waiting.

**scripts/checks/migrations.sh refuses a migration from V122 that holds a lock while it reads or rewrites a table that's already there.** These are refused:

- an index built without `CONCURRENTLY`;
- a foreign key or check without `NOT VALID`;
- a primary key or unique constraint that doesn't use an index built first;
- `SET NOT NULL`;
- a type change;
- a column added with a volatile default;
- `UPDATE` and `DELETE`;
- `VACUUM FULL`, `CLUSTER`, `LOCK TABLE`, and `REINDEX` or `REFRESH MATERIALIZED VIEW` without `CONCURRENTLY`.

A table the migration creates is exempt. For any other, a line of its own lets it through: `-- lock: <why it's held for less than a second>`. A reviewer reads that line the way they read `-- contract:`.

**An index is built concurrently, in a migration of its own.** A concurrent build blocks no write, but it waits for every transaction open when it starts. A build that fails leaves an invalid index, and a failed row in Flyway's history that stops every later try until a person clears it. So the migration:

- lifts the limit for itself: `set lock_timeout = '10min'` first, and `set lock_timeout = '1s'` last;
- runs outside a transaction: `executeInTransaction=false` in its `V<n>__<name>.sql.conf`;
- holds nothing else.

The check enforces all three. Flyway's own lock against a second migrator is now held per session (`spring.flyway.postgresql.transactional-lock: false`). The transactional one is itself an open transaction, so a concurrent build would wait for it forever.

How this was tried: on Flyway 12 and PostgreSQL 18, with a throwaway test, now removed:

- With Flyway's transactional lock, a concurrent build waited for Flyway's own transaction, and failed at the one-second limit.
- With the session lock, the build waited for that transaction and failed at the limit, as expected for a build that keeps the limit. It left `indisvalid = false` and a failed history row, and the next `migrate` refused to go on ("Detected failed migration").
- With the file's shape above, the build waited 3 s for a transaction a test held open, finished valid, and recorded success.

**The database's health is metered and pages.** The chart's monitoring queries (`idleo-database-monitoring`) add five meters:

- connections in use against those allowed;
- connections queued on a lock;
- the oldest open transaction;
- the transaction-ID age;
- the ten tables with most dead rows, on the primary.

Each is a handful of series (Grafana Cloud's free tier is 10,000), and the remote write keeps them. Five alerts read them:

- DatabaseConnectionsNearLimit: over 85% for 5 min. Page.
- DatabaseLongTransaction: a transaction open over 5 min, for 5 min. Page.
- DatabaseLockQueue: over 5 connections queued for 2 min. Page.
- DatabaseTransactionIdsAging: over a billion for an hour. Page.
- DatabaseDeadRowsPiling: over a fifth of a table's rows and 100,000 of them, for 6 h. Digest.

Each alert has a promtool test and the runbook section "Database health" (docs/runbooks/alerts.md). Disk already had DiskFilling, and the standby, archiving and backups already had theirs.

## Alternatives considered

- **A list of "hot" tables, and the rule only for those.** Any table becomes hot as the product grows, and a list rots. The rule covers every table, and the `-- lock:` line lets a small one through with a reason.
- **Measuring each migration's locks on a copy of production's data in CI.** That needs production's data, or a copy its size, in CI, and it would measure today's sizes, not next year's. The static rule, plus the one-second wait, bounds both waiting and holding without it.
- **`lock_timeout` only in the migrations that alter tables.** Every migration's author would have to remember it. One setting covers them all, and the concurrent build, the one statement that needs to wait longer, says so in its file.
- **`spring.flyway.mixed: true`, so a concurrent build can share a file with `SET`.** Every other migration could then mix statements that run inside a transaction with ones that don't, and a half-applied migration would be possible anywhere. A `.sql.conf` scopes it to the one file.
- **Index bloat as a meter.** An accurate figure needs `pgstattuple` reading every index, too heavy for a scrape every 15 s. Dead rows show the same pressure. The runbook gives `reindex index concurrently` for an index that has grown.

## Consequences

- A migration that would have stalled writes is refused in review, and one that meets a lock it can't get waits a second, not forever. The release waits instead of the people using the product.
- Adding a constraint or an index takes two migrations or a `.sql.conf`, and a backfill is a job, not a migration. docs/runbooks/deploying.md, "Locks a migration takes", says how, and how to clear a failed concurrent build.
- A Job that keeps failing on a lock fails the upgrade. Flux leaves it so (`upgrade.remediation.retries: 0`), the release before serves, and the person clears the holder and runs it again.
- Open question: Flyway finds a `.sql.conf` beside a migration when it reads them from a folder (tried). The first real concurrent build will prove it does the same from the control plane's jar.
- The check reads SQL with patterns, not a parser. A statement written to hide from it gets through, as with `-- contract:`. The review is the backstop, and so is the clock (amended 2026-12-14): each week the load test migrates a launch year's data, written on the week-old release's schema, to main's, and fails on a migration that ran in a transaction for a second or more (docs/reference/capacity.md, "Migrations").
