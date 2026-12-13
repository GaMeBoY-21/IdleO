# 0075. Partitions where they pay, and how a table gets them

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

The data has to last years. ADR 0065 measured which tables pay for monthly partitions, and found one: `metering.usage_minutes`, a row per running session a minute, partitioned by month since V13. A daily job, `UsagePartitions`, keeps three months ahead through `metering.ensure_usage_partition`. That function is owned by the migration user, because the application's user can't create tables. There is no catch-all partition, so a minute outside every partition fails loudly.

For the rest, ADR 0065 found partitions would cost more than they save:

- Presence changes: deleting a day of a 10,000-host fleet's 90 days (5.5 million rows) takes 64 ms.
- Notifications and agent commands: the partition key would have to join their unique keys, which make them idempotent.
- The audit log: it is hash-chained.
- The ledger: it is never dropped, and an index serves every query on it at 10 million entries.

A partition is also dropped whole, a month at a time. That keeps people's data up to a month past the period we promise.

Two things were missing:

- Nothing watched the job. If it failed every day, nobody would hear of it until the third month, when every minute would fail to insert and no session could be billed.
- There was no written way to give a table that's already serving its partitions, if a later measurement says one should have them.

## Decision

**Keep ADR 0065's choice.** Partition only where it was measured to pay, which today is `metering.usage_minutes`.

**Watch the partitions ahead.** `metering.partitions.ahead` counts the months past this one that have a partition. It is measured at each start and after each daily run. `UsagePartitionsRunningOut` pages when fewer than 2 remain for an hour (ops/alerts/ledger.yaml, docs/runbooks/alerts.md). The job keeps 3, so the page comes a month or more before minutes would fail.

**A table that's already serving gets partitions by expand and contract** (ADR 0046), in four releases, each in production before the next:

1. **Expand.** A migration creates the partitioned table beside the old one: same columns, the time column in the primary key, and its months made by a function like `ensure_usage_partition`, kept ahead by a daily job and watched by a gauge like this one. The application writes every row to both tables in one statement, and erasure deletes from both.
2. **Copy.** A job copies the old rows across in batches, `on conflict do nothing`, never a migration (ADR 0074). Once it's done, reads move to the new table, and writes still go to both, so the release before reads complete data if it's rolled back to.
3. **Stop writing the old table.**
4. **Contract.** A migration drops the old table, with a `-- contract:` line.

Retention becomes dropping a month whose every row is past the period. The retention rule then drops partitions instead of deleting rows, and the personal data map says data is kept up to a month longer.

## Alternatives considered

- **Partition presence changes, notifications, offers and agent commands now, because they only grow.** ADR 0065 measured them and found nothing to gain. Doing it anyway would keep people's data longer and weaken idempotency. The load test now reports a hot statement that reads a whole growing table (ADR 0071), and its database meters show dead rows piling up (ADR 0074). Either is the measurement that would reopen this.
- **A catch-all partition for usage minutes.** A minute would then never fail to insert. But a month left unmade would fill the catch-all unwatched, and making that month later would have to read the catch-all under a lock. Failing loudly, and paging two months ahead, is better.
- **pg_partman.** It would make and drop months by itself. But it's an extension CloudNativePG's minimal image doesn't carry, and one table needs only one function and one job.

## Consequences

- A silent failure of the job is now a page with a month or more to spare.
- Open question for the product owner: when usage minutes may be dropped. They are money records, kept for `legal.retention.money-records`, which waits on the lawyer's confirmation. Once that period is confirmed, dropping old months is a retention rule on partitions, as step 4 above describes. Until then nothing is dropped, which is the safe side for money.
- The ledger, the reservation changes and the session events also grow forever, and they are money records. Partitioning any of them would put the month into the ledger's idempotency key (`txn_id, account, owner, lot`). That is a change to the money rules, so it's the product owner's to decide, and only once a measurement shows the indexes no longer serve them.
