# Capacity

What the service carries, measured with `scripts/load/run.sh` (ADR 0065). The runbook, [capacity.md](../runbooks/capacity.md), says what to do when a limit is near.

## How it's measured

The server in production's shape (`deploy/helm/idleo/values-load.yaml`): three control planes, PostgreSQL with its standby, Valkey. Its database holds a launch year: 10,000 listed hosts, 10 million ledger entries, 3 million usage minutes, 1 million sessions, about 7 GB. Beside it, off its CPU account:
- `agent/swarm`, which opens a mutual-TLS stream for each host, heartbeats every 5 seconds, accepts offers, runs the sessions and reports their minutes, as the agent does;
- k6, which sends the mix of calls the apps, the command line and the console make (`scripts/load/api.js`).

A run fails when a budget is missed. It is refused, whatever it says, if the machine itself ran out of memory: those numbers are the machine's.

## Against itself

The weekly run (`load.yml`, ADR 0071) doesn't judge a runner against the budgets: runners differ too much (below). `scripts/load/compare.sh BASELINE` measures main's server, then BASELINE's (main a week before), then main's again, on one runner with one set of data and one load. It fails on a figure that both of main's runs make more than 15% worse than the baseline's, and by more than 20 ms (a count, 10). The figures: the API's p95 for each kind at the steady rate and the peak, failed and unsent requests, the agents' ack and Welcome p95s, and streams lost. The table is in the run's summary and in `comparison.txt` in the artifact.

**Migrations.** The year's data goes in first on BASELINE's server, with its schema and its own `seed.sql`, as production's was written by the release before. Main's server then migrates it, as a release does, and each of the week's migrations is timed from Flyway's history (`execution_time`) into `migrations.txt`, printed after the comparison. One that ran in a transaction for a second or more held its locks that long, which ADR 0074 forbids, and the comparison fails. A concurrent index build, outside a transaction, doesn't stop writes: its time is only reported. A migration that can't get a lock within its second fails main's rollout, and with it the run.

**Plans.** Every run ends by explaining its statements, the costliest first, as PostgreSQL would run them for any values (`EXPLAIN (GENERIC_PLAN)` from `pg_stat_statements`' text, `scripts/load/plans.sql`), into `plans.txt`. A hot statement (a second or more of the database's time in the run) whose plan reads the whole of a table that grows without end (`GROWING` in `report.py`) is an index lost or never made: it fails a run against the budgets, and a comparison when the baseline didn't read it whole at any cost (its run has less data than the last one, so its jobs are cheaper there) and each of the candidate's runs that had the statement did (with little data PostgreSQL reads a table whole though its index is there). A statement is matched between runs without its values, which are written as they were on a connection that had it prepared before the counters were reset. The first found this way: `select distinct time_zone from identity.users`, 32 ms on each turn of the weekly earnings, now a step down `users_by_time_zone` for each zone (V121; 0.04 ms at 200,000 accounts).

## Before and after

On a Mac with 10 cores, Docker given 7.75 GB for everything, the generators included. 95th percentiles.

| | Before | After |
| --- | --- | --- |
| API at 9 requests a second | Read 383 ms, write 414 ms | |
| API at 30 a second | Read 10.6 s, write 11.5 s, 7% failed | |
| API at 90 a second, 3,000 hosts connected | Not possible | Read 48 ms, write 132 ms, booking 103 ms, none failed |
| API at 300 a second, 3,000 hosts connected | Not possible | Read 283 ms, write 627 ms, booking 402 ms, none failed |
| 1,000 hosts connecting, 10 a second | 191 connected after 7 minutes | |
| 10,000 hosts connecting | 927 at most | All, at 120 a second, none lost or refused |
| 10,000 hosts connected, at rest | Not possible | 1.2 cores across three control planes, 0.3 for the database, 0.1 for Valkey; about 950 MB a control plane |

The 300-a-second rows are the first day's. A later run the same day, with the waste in tracing and garbage collection gone, gave reads 31 ms, writes 37 ms and bookings 50 ms at 300 a second with 3,000 hosts, none failed. Runs after that, on data with thousands of leftover sessions and unsent emails and a Mac short of memory, were slower: it has not been repeated since.

**With the pooler and without it**, on 9 December 2026: one GitHub runner (4 cores, 16 GB, every core busy), one set of data, three measurements in a row at a fifth of the targets (2,000 hosts, 200 requests a second at the peak). The p95 at the peak:

| | Without | With | Without again |
| --- | --- | --- | --- |
| Read | 1,694 ms | 3,414 ms | 1,612 ms |
| Write | 2,246 ms | 3,093 ms | 2,513 ms |
| Booking | 1,995 ms | 4,591 ms | 1,992 ms |
| Admin | 1,751 ms | 4,710 ms | 1,358 ms |
| Failed requests | 0 | 98 | 0 |
| Agents' streams lost | 0 | 11 | 0 |

So the pooler stays off (`database.pooler.enabled`, ADR 0065). Every budget was missed all three times: this runner was a slow one, so read these against each other, never against the budgets.

**Never compare two runners.** They differ in speed by as much as two: loading the same ledger (`seed.log`) took 827 s on one and 1,668 s on another, and reads at the peak went from 53 ms to several seconds with it. An earlier pair that had the pooler far ahead had it on the faster runner.

**Not measured yet: the full targets together** (10,000 hosts with 300, then 1,000 requests a second), and twice them. They need more memory than that Docker has: three control planes, two databases and the generators take over 7.5 GB, and the machine then kills whatever it likes. They wait for the rented server (deploying.md, "Going live (S5)", step 4), and its size is chosen from the result.
