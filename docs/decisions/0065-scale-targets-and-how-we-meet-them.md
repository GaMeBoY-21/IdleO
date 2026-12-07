# 0065. Scale targets and how we meet them

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

Until now nothing said how many people the service must carry, and nothing measured it. This sets the targets for the launch year, says what holds them, and what gives way next. The numbers, before and after, are in [docs/reference/capacity.md](../reference/capacity.md); what to do when a limit is near is in [docs/runbooks/capacity.md](../runbooks/capacity.md).

**The targets:**

| | Launch year |
| --- | --- |
| Hosts connected | 10,000 |
| Sessions running at once | 2,000 |
| Accounts | 100,000 |
| API requests | 300 a second sustained, 1,000 a second for 5 minutes |
| Usage minutes | about 3 million a month |
| Ledger entries | about 10 million a year |

**The budgets at that load:** reads 150 ms at the 95th percentile, writes 300 ms, a booking 500 ms, no errors but deliberate 429s, the database under 60% of its CPU. Twice the targets must work by adding replicas, with no change to the code.

`scripts/load/run.sh` measures them: the server in production's shape on the Mac's k3d, a year's data, ten thousand real mutual-TLS streams (`agent/swarm`) and the API's mix of calls (k6). Before any change, on a year's data, it carried 9 requests a second, and 10,000 hosts never got past 927 connected.

## Decision

**Every question about one owner is answered by an index.** An owner's side of the ledger (a host's earnings, a renter's refunds) is `ledger_entries_by_owner`, with the sums' columns in it. Each was a read of every entry of its account, 10 seconds long. A renter's history is read from its newest entries back, never whole. Lists page by key, never by offset.

**The fleet is read once for everyone.** Matching, quotes and availability all need every listed host, its presence and whether it's busy. `Fleet` (scheduling) reads that once for everyone who asks within `scheduling.fleet-max-age` (3 s), on each instance. So the view may be a few seconds old, and nothing is decided on that alone:
- a match reads the hosts it is about to offer again, ten at a time, at their price now, and locks the one it takes as before;
- "no GPU is free" is only ever said from a view read after the question was asked;
- a host this instance has just matched is taken out of its view at once.

**Agents connect in turn.** Connecting takes some twenty statements, and the fleet comes back together after an outage. `ConnectQueue` lets `agentgateway.connects-at-once` (4) through at a time on each instance, fewer than its database connections. Another waits up to 5 seconds, then is told `UNAVAILABLE`, and its agent backs off with full jitter (`agent/agent/src/backoff.rs`). An instance that stops tells its agents to reconnect at most 200 a second, over at most 20 seconds. Agents' calls run on virtual threads: on gRPC's own pool each waiting call was a platform thread.

**Sweeps ask one question for the fleet, not one a host.** The command sweep asks which hosts have something due. Only a host's latest status message is kept.

**Reports read the standby.** The money reports and the control room's figures use `@Standby`, connections of their own to the standby, or to the primary while there is none. Never for money about to move, nor for what must see what was just written.

**A service outside the cluster keeps its trouble to itself.** Razorpay, RazorpayX, object storage, what mints its credentials, and the sign-in provider are each called through an `OutsideService`: at most 5 calls at once from an instance (2 for the sign-in provider), fewer than its database connections, because some are made while one is held. After five failures in a row it isn't called for 15 seconds, then one call tries it. A call refused there was never sent, and fails as one that couldn't connect, which each client already handles (for money: as unknown, and asked about again). Every call has a timeout. Email needs no such guard: its listeners run three at a time, after the commit. The image scanner calls us.

**The JVM is told what it runs in.** G1 by name (under 1.8 GB the JVM picks the serial collector, which stops every stream for a whole collection), half the container's memory for the heap, and a bound on direct buffers.

**Tables are partitioned where it pays, and only there.** `metering.usage_minutes` is partitioned by month. The others that only grow were measured, not assumed: removing one day of presence changes from 90 days of a 10,000-host fleet's (5.5 million rows) takes 64 ms, once a day. Partitions would save nothing, would keep people's data up to a month past the period we promise (a month is dropped whole), and would cost notifications and commands the unique keys that make them idempotent. The audit log is hash-chained and kept 8 years. The ledger is append-only and never dropped, and at 10 million entries every query on it is served by an index.

**Autovacuum runs after 2 to 5% of a table has changed**, not 10 to 20%: a fifth of ten million rows is months of changes, and an index can answer alone only where the table has been vacuumed.

**Valkey stays one instance.** It holds only what may expire (ADR 0011), and a restart takes a second or two. While it is down:
- presence is unknown, never "offline": a booking waits and is tried again, and no session is stopped;
- request limits let requests through, and say so in the log;
- live updates and commands fall back to their sweeps, every few seconds.

A second Valkey would be one more thing to fail over, to save seconds of that.

## Alternatives considered

- **A cache in Valkey instead of each instance's own view of the fleet:** one read for all instances instead of one each, but every quote would then fetch and parse ten thousand hosts. Reading them once every 3 seconds on each instance costs less.
- **Filtering hosts in SQL:** presence is in Valkey, so the database can't know who is online. Writing presence to it would be 2,000 writes a second.
- **Monthly partitions for every table that only grows:** measured, and above.

## Consequences

- A host that comes online is offered sessions within 3 seconds, or at once to a booking nobody else can take.
- A report may be a few seconds behind the page beside it.
- A new query about one owner of a large table needs its index in the same change, and a new job that looks at the whole fleet asks once, not once a host.
- What gives way next, and when to add a replica or a larger database, is in the runbook.
