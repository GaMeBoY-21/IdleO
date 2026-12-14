# 0064. One path: push to main

- **Status:** Accepted (amended 2026-12-03: one deploy for both environments, no dependency bots). Supersedes ADR 0044's branch-and-merge way of working and how ADR 0046 deployed.
- **Date:** 2026-12-02

## Context

IdleO has one developer. Since ADR 0044's amendment of 2026-11-16 every change is pushed straight to main. Three other paths were still left:
- staging's deploy, a branch merged by a workflow;
- production's step up from staging, a workflow run by hand;
- the dependency bots' branches.

None of these adds a second pair of eyes, because there is no second person. Each was another set of runs, another queue, or a second state for production to drift from. Production pinned 5c3175f for weeks while staging moved on.

## Decision

There is one path: **push to main.**

**One deploy, for both environments.** The images workflow's last job, "deploy", runs on every push to main:
1. The images are built, scanned (every fixable CRITICAL or HIGH finding fails), pushed, signed keylessly and attested, and the chart is published and signed (ADR 0045, ADR 0048).
2. The job pins main's newest build in both `deploy/clusters/staging/idleo/release.yaml` and `deploy/clusters/production/idleo/release.yaml` (`scripts/deploy/release.py`), and verifies every image's and the chart's signature, bill of materials and provenance for each (`verify-release.sh`).
3. It waits, up to an hour, for main's push suites (`scripts/deploy/suites-passed.py`). Every workflow a push to main ran, on that commit or on any commit since the release that runs now, is judged by its newest run there, and each must have succeeded.
   - One that failed stops the deploy and turns the job red.
   - One that was cancelled was replaced by a newer push, whose own deploy follows.
   - The images workflow itself isn't judged: its build is the release, published only after its scan passed.
4. It commits **"deploy <sha>"**, both release files and nothing else, straight to main as the deploy app (`scripts/deploy/commit-release.sh`), rebasing and retrying if main moved, never forcing. The concurrency group `deploy` keeps only the newest build deploying.

**Amended 2026-12-14, after a day when no build deployed:** each push cancelled the checks still running for the one before, so no commit ever had all its suites pass. Now on main a running check always finishes; a newer push only replaces a run still waiting to start (`cancel-in-progress: ${{ github.ref != 'refs/heads/main' }}` in every push workflow). The commit that a finished set of checks belongs to deploys, and a deploy never pins a build older than the one production runs (`commit-release.sh` stops without a push).

What still holds:
- **Only green builds deploy.** A build whose push suites didn't all pass is never pinned.
- **Images stay signed and pinned by digest.** Flux and Kyverno verify them again in each cluster (ADR 0046, ADR 0048).
- **The canary rolls back by itself.** Flagger releases the control plane to 10, 25, 50, then 100% of the API's traffic, and rolls back on errors, latency or session starts (ADR 0046).
- **Only the workflow writes a `release.yaml`.** Rolling back is reverting its "deploy" commit, which brings back the pins it replaced.
- **Nothing force-pushes main.**

**No dependency bots.** No bot opens, pushes or merges an update. GitHub's vulnerability alerts stay on: they are only notifications. Dependencies are updated in ordinary rounds, pushed to main like any change, when the nightly scan (`scan.yml`) or `pnpm audit` (the web check) flags something, or when a round needs a newer release. The deploy app keeps only Contents: write, which the deploy job asks for.

**No other branches.** Main is the only branch on GitHub and on the Mac. Work that might be wanted later is kept as a patch in `private/branch-archive/`.

## Alternatives considered

- **Staging first, production by hand.** Production lagged staging by weeks, and the two pinned different builds with no one comparing them. With one deploy, what the push suites and the canary proved is what runs in both places.
- **A bot that merges its own branches when they're green.** It needs the deploy app to hold more permissions (workflows, checks, statuses, issues), and it lands changes no one chose. An update round chosen from the scan or the audit lands only what was needed, with the same checks.
- **Flux's image automation.** It would commit from the cluster with a write token held there, and deploy without knowing whether the push suites passed.

## Consequences

- A change reaches staging and production when its push suites finish (about 15 minutes for the control plane's), as one commit.
- Production has no human gate. The push suites, the signature checks and the canary are the gate, and the nightly long suites read the morning after. A regression only a long suite catches can reach production before the morning read.
- Dependencies age between rounds. The nightly scan's alerts (a ticket while it's red, a page once a finding is a week old) and `pnpm audit` on every web push are what start a round.
- If a second developer joins, or at go-live (S5), this can be reversed: branches with required checks come back (ADR 0044), and production can go back to a deliberate step of its own.
- Open question: whether production should wait for a night of long suites on the build before it moves, once there are real renters.
