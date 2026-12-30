# Service levels

What IdleO promises itself about being up, being fast and not losing data (ADR 0076), how each is measured, and what alerts when it slips. The alerts are `ops/alerts/slo.yaml`; what to do is in docs/runbooks/alerts.md.

## Objectives

Each objective is counted over a rolling 30 days. Its error budget is what it leaves over: 99.9% leaves 0.1% of requests that may fail.

| Objective | Target | Error budget | Measured by | Not counted |
|---|---|---|---|---|
| API available | 99.9% of API requests answer without a server error (5xx) | 0.1%, about 43 minutes of everything failing | `http_server_requests_seconds_count` by `status` | Health probes (`/actuator`), the scanner's internal API (`/internal`) |
| API fast | 99% of API requests answer within 1 s | 1% | `http_server_requests_seconds_bucket{le="1.0"}` against the count | The same, and the three streams that stay open by design: a session's events, a person's messages and the control room's |
| GPU in time | 95% of sessions booked while a matching host was free reach a GPU within 2 minutes | 5% | `sessions_time_to_gpu_seconds_bucket{host_free="true", le="120.0"}` against the count | Sessions booked while no matching host was free (`host_free="false"`: the booking's own match offered none, as while starts were paused or presence couldn't be read); bookings that never reached a GPU (SessionsFailing counts those) |

Requests that never reach the control plane, for example because Cloudflare or the load balancer is down, aren't in these meters. The outside uptime check sees those (docs/runbooks/monitoring.md, "From outside: the uptime check").

**Alerts.** Each objective has two:

- **…BudgetBurning pages** when 2% of the month's budget went in the last hour, or 5% in the last six, and the last 5 or 30 minutes still burn as fast. A burst that has stopped doesn't page.
- **…BudgetDraining is a digest** when three days' rate would spend more than the month's budget, and the last six hours agree.

A floor of requests or sessions in the long window keeps a quiet night's handful from paging.

**How much budget is left,** for API availability, in Grafana Cloud's Explore (the others are alike):

```promql
1 - (
  sum(increase(http_server_requests_seconds_count{job="control-plane", uri!~"/actuator.*|/internal/.*", status=~"5.."}[30d]))
  / sum(increase(http_server_requests_seconds_count{job="control-plane", uri!~"/actuator.*|/internal/.*"}[30d]))
) / 0.001
```

1 is a whole budget, and 0 or less means it's spent.

**When a budget is spent:** the next work on that area is what spent it, before new features there. The product owner can decide otherwise for a given month, and says so in the release's notes.

## Money

Money isn't an objective with a budget: it is right every time.

- The ledger balances: the database refuses an unbalanced transaction, and LedgerUnbalanced pages if one is ever found.
- A minute is billed only on two witnesses (ADR 0017).
- The nightly checks page when they fail or go silent (ops/alerts/ledger.yaml).
- Payouts are in test mode. Their objective, paid on the host's own Monday, comes with live payouts (ADR 0040).

## Data loss and recovery

The RPO is the most data a loss can cost. The RTO is how long until people can use IdleO again. Measured figures are from ADR 0047's drills on this Mac's cluster.

| What's lost | RPO target | RTO target | Measured | How |
|---|---|---|---|---|
| A control plane, or one database instance | 0 | 1 minute | Writes refused for 16 to 25 s while the standby is promoted | The standby has every commit (synchronous while it's there) and the operator promotes it (docs/runbooks/database.md) |
| The database: both instances and their disks | 1 minute | 1 hour | 5.6 to 29.5 s lost; restored in 52 to 55 s at the drill's size | Point-in-time restore from R2: WAL archived at least every 30 s, a base backup daily, 28 days kept (docs/runbooks/backups.md) |
| A mistake in the data, such as a bad script or a wrong deletion | Restored to the moment before it | 1 hour | As above | The same restore, to a chosen moment |
| The whole server | 1 minute | 4 hours | Drill of 2026-12-30: 4 s lost; every ledger check passing 5 min 22 s after the loss. The cloud's own steps weren't in it (below) | A new server from `infra/` (OpenTofu, cloud-init), Flux from git, the database restored from R2 (docs/runbooks/going-online.md) |
| A bad release | 0 | 15 minutes | A canary rolls back by itself; a revert takes as long as a release | Flagger, and reverting the "deploy" commit (docs/runbooks/deploying.md) |

**With three servers** (ADR 0047, "What three nodes add"), losing a whole server becomes the first row: the control planes and the database's instances sit on different nodes, so the standby on another one has every commit and is promoted. That means an RPO of 0 and an RTO of 1 minute. This holds once the database's volumes are network or replicated storage, so a rebuilt instance has somewhere to land. Losing all three, or the region, stays the database row: R2 holds the backups, and a new cluster is built from git.

### The drill of the whole server (2026-12-30)

A practice cluster with ten laptops online, three jobs running, one job booked four seconds before the loss, a payout being sent and 9 of 20 GB of an upload received was destroyed, disks and all, and built again from this repository and its backups.

| After the loss | What was true |
|---|---|
| 5 min 2 s | The cluster and the database were back (the images were already built; production pulls its own) |
| 5 min 22 s | Erasures put back (2 accounts) and every ledger check passing |
| 6 min 10 s at most | All ten laptops online again, with nothing done to them |
| 13 min | The three jobs (a template that may safely start again), started again at 5 min to 5 min 7 s, had finished and settled |

Lost: the job booked 4 s before, and nothing else. Its laptop ran it to the end, and its files were left in storage with no row (backups.md). No ledger entry was lost and no minute billed twice. RazorpayX was asked for the payout 7 times under one idempotency key and made one. Both erased accounts stayed erased.

The 20 GB upload took its other 150 parts after the restore, but the drill's script sent a full-size last part, so completing it was refused. So a second loss was run at once, rebuilt from the backups made since the first under a third name, as the runbook says: a 1 GB upload with 7 of 15 parts sent took the other 8, completed and was ready. That time the ledger checks passed 5 min 54 s after the loss.

**Not in the drill,** because it needs a real account: OpenTofu making the server, k3s's first boot (the server workflow does it on a GitHub runner in about 2 minutes), DNS, certificates, Flux reading git and SOPS, pulling the images, and the time until a person notices and starts. The 4-hour target is the allowance for those.

### When a provider is lost

| What's lost | Data lost | Down | What still works |
|---|---|---|---|
| Cloudflare (the API and the sites go through it) | None | As long as Cloudflare is | Jobs that are running: agents connect straight to the server (`agents.`, not proxied). Its DNS and R2 are Cloudflare's too |
| R2 | None while the server lives | Uploads and downloads | Running jobs, billing and the API (drilled: 4 minutes without it, a job ran through and all 11 of its minutes were billed; all ten laptops stayed online; the backups caught up 5 s after it returned). Payouts and refunds wait (ADR 0101), and the write-ahead log piles up on the server's disk until it's back |
| R2 and the server together | Everything since the last good backup left R2, or all of it if R2's copy is gone | Until there's a backup to restore | Nothing. There is one copy of the backups |
| Firebase | None | New sign-ins | Signed-in browsers, API keys and laptops (drilled: a signed-in call answered and all ten laptops stayed online with the stand-in down). A browser's sign-in lasts up to an hour without Firebase |
| Resend | None | Email | Everything else. Emails wait and are retried (outside-effects.md): after a 2-minute outage one arrived 63 s after it ended, and one saved as the control planes were killed arrived 69 s later (they were back in 8 s, and the booking made with it ran) |
| The region | As for the whole server: the backups are in R2, not in the server's region | As for the whole server, plus changing the region in `infra/aws.tf`, or choosing the other provider (`IDLEO_SERVER_PROVIDER`) | Not drilled |

## A second server, before real payments?

For the product owner to decide. Prices a month, before tax: DigitalOcean's `s-4vcpu-8gb` $48 and `s-8vcpu-16gb` $96 (its pricing page, read 2026-12-30), AWS's `c6a.xlarge` with disk and address $81.03 (ADR 0080).

| | Cost a month | Data lost when a server dies | Down when a server dies | Work |
|---|---|---|---|---|
| Today: one server | $48 (DigitalOcean), $81 (AWS) | Up to about 30 s | Minutes to hours, by hand (above) | None |
| Two: a standby copy of the database on a second | $96, $162 | About none, while the second is up | As today: two servers can't decide by themselves which one is alive, so a person still does | A second server in `infra/`, a network between them, the replica's settings and a runbook for promoting it |
| Three: k3s across all three (ADR 0047, "What three nodes add") | $144, $243, plus a load balancer (DigitalOcean's start at $12) or a movable address | None | About 1 minute, by itself | k3s's embedded etcd instead of SQLite, replicated or network volumes, and the drills again |
| Or: one larger server | $96 (DigitalOcean, `s-8vcpu-16gb`), about $150 (AWS, `c6a.2xlarge`) | As today | As today | A resize. It buys room, not safety |

Two servers lower what is lost, not how long we're down. A lost server can't pay a host or refund a renter twice, since money goes out only once it is in the backups (ADR 0101). What real payments add is renters' money coming in during those last 30 seconds: the daily reconciliation with Razorpay credits a payment whose order survived, and lists one whose order didn't for an admin (ADR 0039). The advice: stay on one for the pilot, and go to three, not two, when being down for a few hours once would cost more than a year of the difference (about $1,200).

The restore drill (`ops/backup/drill.sh`) runs on the Mac's cluster and records both figures each time (backups.md). The RTO grows with the data: re-measure it once production's database passes 10 GB.
