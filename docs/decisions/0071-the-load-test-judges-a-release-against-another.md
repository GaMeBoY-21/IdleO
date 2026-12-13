# 0071. The weekly load test judges a release against another

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

The weekly load test (ADR 0065, `.github/workflows/load.yml`) ran a fifth of the targets on one GitHub runner and failed when a p95 missed its budget. It missed them every week, so it was red for weeks and told nobody anything. The runners are the reason: they differ in speed by up to two. The same ledger took 827 s to load on one and 1,668 s on another, and reads at the peak went from 53 ms to several seconds with it (docs/reference/capacity.md). A runner's absolute figure says which runner it was, not whether the service got slower.

## Decision

**The weekly run compares main's server with the server main had a week before, on one runner, with one set of data and one load.** `scripts/load/compare.sh BASELINE` measures three times in a row:
1. this tree's server;
2. the baseline's, its control plane and chart installed over the same database (`LOAD_SERVER`, scripts/k8s/up.sh);
3. this tree's again.

The load, the seed and the report are this tree's every time, so both releases are measured with one instrument. The baseline runs on the newer schema, which expand and contract (ADR 0046) promises it can, as it does during every canary. `report.py --compare` fails on a figure that **both** of this tree's runs make more than 15% worse than the baseline's, and by more than a floor (20 ms for a time, 10 for a count). Requiring it of both cancels the drift the leftover data gives later runs. The figures are:
- the API's p95 by kind (read, write, booking, admin) at the steady rate and at the peak;
- failed requests and requests never sent;
- the agents' ack and Welcome p95s;
- streams lost.

**The absolute budgets are measured where they mean something:** on the rented server, before it opens to users (deploying.md, "Going live", step 4). By hand, `load.yml` with the baseline `none` still measures a runner against them, as a question rather than the suite.

## Alternatives considered

- **Keep the absolute budgets and loosen them to what a slow runner gives.** That gives a number that passes on a slow runner and hides a 2× regression on a fast one.
- **A baseline stored from an earlier week's run.** That compares two runners again.
- **Two runs, baseline then candidate.** Leftover data makes the later run slower, so it blames whichever release goes second. Three runs with the candidate on both sides cancel that.
- **A larger runner or a machine of our own for every week.** That costs money each week for a question one runner answers by comparison.

## Consequences

- A red weekly run now means main made something slower in the last week. Its summary names the figure, and the artifact has the three runs.
- A run takes about 90 minutes, three image builds and rollouts included: the job's limit is 180.
- A change that makes the service faster isn't celebrated, and one that's slower by less than 15% isn't caught week by week. Several such weeks in a row are, against the absolute budgets on the rented server.
- Open question: where the absolute run on a server of production's size happens before launch. It is either production's own server before it opens (a seeded database and a second stack beside the release) or an identical server rented for an hour. That choice is the product owner's (private/reports/backend-10.md).
