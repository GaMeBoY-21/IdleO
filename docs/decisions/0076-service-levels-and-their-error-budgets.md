# 0076. Service levels, error budgets and burn-rate alerts

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

The alerts so far were fixed thresholds:

- ApiErrors: more than 2% server errors for 5 minutes.
- SlowApi: the 95th percentile over 1 s for 10 minutes.
- SessionsFailing, AgentsDropped and the rest.

They say "now is bad", but not "this month is going badly". Each one is also two kinds of wrong. A brief burst of failures pages someone at night even though the month can easily afford it. And a steady 1% of failed requests never fires, though over a month it's ten times what we'd accept.

Nothing wrote down what we promise ourselves. The figures for losing data and getting back (RPO, RTO) were measured in ADR 0047's drills, but never stated as targets.

## Decision

**Three objectives over a rolling 30 days** (docs/reference/service-levels.md), each from a meter that already exists with fixed buckets:

- **API available:** 99.9% of API requests answer without a 5xx.
- **API fast:** 99% of them answer within 1 s. The two streams that stay open by design are left out.
- **GPU in time:** 95% of sessions booked while a matching host was free reach a GPU within 2 minutes of booking. A session counts when its booking's own match offered it a host (`sessions.host_free_at_booking`, the timer's `host_free` tag). One booked while no host was free waits for supply, which isn't a fault of ours.

**Alerts on how fast each budget burns** (ops/alerts/slo.yaml), using the multiwindow, multi-burn-rate shape from Google's SRE workbook:

- **A page** when 2% of the month's budget went in an hour (14.4 times the pace that lasts the month), or 5% in six hours (6 times), and a window a twelfth as long still agrees.
- **A digest** when three days' pace would spend the month's budget, and six hours agree.

A floor on the number of requests or sessions keeps a quiet night from paging. The burn alerts replace ApiErrors and SlowApi. Their runbook sections stay where they were, rewritten, and GPU in time has its own.

**Money is not an objective with a budget.** It is right every time, and its invariants page already (ops/alerts/ledger.yaml).

**RPO and RTO targets** for each kind of loss, with what has been measured beside them:

| What's lost | RPO | RTO |
|---|---|---|
| An instance | 0 | 1 minute |
| The database | 1 minute | 1 hour |
| A mistake in the data | the moment before it | 1 hour |
| The whole server | 1 minute | 4 hours |
| A bad release | 0 | 15 minutes |

**When a budget is spent,** the next work on that area is what spent it. The product owner can decide otherwise for a month.

## Alternatives considered

- **Keep the fixed thresholds.** They were simple, but they paged on bursts the month could afford and stayed quiet on a slow leak. One rule, burn rate, covers both.
- **Recording rules for each ratio,** as the workbook suggests. They would shorten the expressions, but they are a second kind of rule for the ruler and for `scripts/checks/ops.sh`. At three objectives the plain expressions are still readable, and each alert stands alone. Revisit at more objectives.
- **Objectives for sign-in, the agents' streams and lease renewals.** Our side of sign-in is API requests, so API available covers it, and the identity provider's keys have their own page (ADR 0072). The streams and renewals have no meter yet that tells our failure from a host's home connection: `sessions.leases.not_renewed` counts leases whose credit ran out, which is correct behaviour, not a failure. They wait for that meter, rather than an objective that pages on renters' empty wallets.
- **Payouts paid on time.** Payouts are in test mode. The objective comes with live payouts (ADR 0040).

## Consequences

- A slow leak of errors is now a digest within days, and a burst the month can afford no longer pages.
- The page names how fast the budget is going, and the reference page says how much is left.
- The product owner approved the objectives on 2026-12-14, with GPU in time counting only sessions booked while a matching host was free. 99.9% and 99% are usual for a service run by one person on one server. The server alone can't promise more: the whole server's RTO is 4 hours, and one such loss a month would spend API available's budget about six times over. Raise them once there's a second server.
- The policy for a spent budget is approved as written, and the product owner owns it.
- The whole server's RTO is a target, not a measurement. It needs a drill on a server of its own, which costs money: the product owner's call (see the open question in ADR 0071).
