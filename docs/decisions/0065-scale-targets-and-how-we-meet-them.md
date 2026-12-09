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

**Sweeps ask one question for the fleet, not one a host.** The command sweep asks which hosts have something due. Only a host's latest status message is kept. A page of sessions reads what it shows for all of them at once, where it was ten statements each.

**The instances share the running sessions.** Metering goes over a running session every 15 seconds (`metering.turn-every`, and never less than eight times in a lease, so a session at its spending cap is stopped before its lease runs out), by one instance, where every instance went over every session every 5 seconds. One that has ended is still gone over on the next tick. Who is charged for what doesn't change: minutes are decided from the same records, under the same lock.

**A backlog of events comes back a little at a time.** A listener's try is counted as the event is handed back, and listeners run a few at a time. After a mail server stopped answering, thousands were handed back every 30 seconds and used up their tries in line. Now at most 500 come back in a turn.

**Reports read the standby.** The money reports and the control room's figures use `@Standby`, connections of their own to the standby, or to the primary while there is none. Never for money about to move, nor for what must see what was just written.

**Connections can be pooled, and aren't yet.** A PostgreSQL connection is a process with its own memory, so the database can't have one for every connection of every control plane: at twice the targets they would want about 140, and it has room for 100. PgBouncer (CloudNativePG's `Pooler`, two pods) lends one for a transaction, 20 to a pod, so adding a replica adds none. Nothing of a session outlives its transaction through it. So the job locks (`OneAtATime`), which are the session's, use direct connections (`DatabaseConnections`); the wallet check sets its snapshot inside its own transaction; and the limits each connection asked for (ADR 0062) are the database's own defaults, since the pooler passes no options on. The migration Job and operator commands connect directly. It has one switch, `database.pooler.enabled`. Off, nothing of it is deployed, so its image is neither run nor scanned. Once it's on, `database.pooler.bypass` goes round it.

It is off because it was slower. On 9 December 2026 one machine measured the same data without it, with it and without it again, at a fifth of the targets. At the peak, reads took 1,694, 3,414 and 1,612 ms (p95) and bookings 1,995, 4,591 and 1,992; 98 requests failed and 11 streams were lost with it, none without (docs/reference/capacity.md). The likely reason is that it solves a shortage we don't have: three control planes ask for about 30 connections of the database's 100, while its two pods took 0.4 of a core from a machine with none to spare. What the 98 failures were isn't known, as that run's logs weren't kept. Measure again on the rented server, and before the control planes need more connections than the database has.

**Our trouble never signs anyone out.** Signing a request in reads the database, before any controller. A failure there used to come out as 401, and the app signed the person out; measured while the primary was killed. `FilterFailures` answers it as the server error it is.

**A service outside the cluster keeps its trouble to itself.** Razorpay, RazorpayX, object storage, what mints its credentials, the mail server and the sign-in provider are each called through an `OutsideService`: at most 5 calls at once from an instance (2 for the sign-in provider), fewer than its database connections, because some are made while one is held. After five failures in a row it isn't called for 15 seconds, then one call tries it. A call refused there was never sent, and fails as one that couldn't connect, which each client already handles (for money: as unknown, and asked about again). Every call has a timeout. The image scanner calls us.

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

- **More connections instead of a pooler:** each costs the database several megabytes and a process, and the number grows with every replica, a canary's too.

## Consequences

- With the pooler on, losing the database's primary costs reads about 28 seconds (20 of them the promotion), against 16 to 25 without it (ADR 0047): the pooler's own reconnecting is the rest.
- With it on, the pooler is one more thing that must run. Both its pods gone is the API gone, until the operator makes new ones; the runbook says how to go round it.
- A host that comes online is offered sessions within 3 seconds, or at once to a booking nobody else can take.
- A report may be a few seconds behind the page beside it.
- A new query about one owner of a large table needs its index in the same change, and a new job that looks at the whole fleet asks once, not once a host.
- What gives way next, and when to add a replica or a larger database, is in the runbook.
