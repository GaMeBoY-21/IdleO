# Capacity

What the service carries, measured with `scripts/load/run.sh` (ADR 0065). The runbook, [capacity.md](../runbooks/capacity.md), says what to do when a limit is near.

## How it's measured

The server in production's shape (`deploy/helm/idleo/values-load.yaml`): three control planes, PostgreSQL with its standby, Valkey. Its database holds a launch year: 10,000 listed hosts, 10 million ledger entries, 3 million usage minutes, 1 million sessions, about 7 GB. Beside it, off its CPU account:
- `agent/swarm`, which opens a mutual-TLS stream for each host, heartbeats every 5 seconds, accepts offers, runs the sessions and reports their minutes, as the agent does;
- k6, which sends the mix of calls the apps, the command line and the console make (`scripts/load/api.js`).

A run fails when a budget is missed. It is refused, whatever it says, if the machine itself ran out of memory: those numbers are the machine's.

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

On a GitHub runner (4 cores, 16 GB), a fifth of the targets, 2,000 hosts and 200 requests a second at the peak, once each, with every core busy:

| | Straight to the database | Through the pooler |
| --- | --- | --- |
| Read | 365 ms, missed | 53 ms |
| Write | 415 ms, missed | 69 ms |
| Booking | 452 ms | 92 ms |
| Failed requests | 0 | 0 |

These two can't be compared: they ran on different runners, and loading the same ledger took 1,191 s on the first and 827 s on the second. So this says nothing for or against the pooler, which stays off (`database.pooler.enabled`) until both have been measured on one machine.

**Not measured yet: the full targets together** (10,000 hosts with 300, then 1,000 requests a second), and twice them. They need more memory than that Docker has: three control planes, two databases and the generators take over 7.5 GB, and the machine then kills whatever it likes. They wait for the rented server (deploying.md, "Going live (S5)", step 4), and its size is chosen from the result.
