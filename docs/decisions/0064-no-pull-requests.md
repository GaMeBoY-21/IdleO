# 0064. No pull requests

- **Status:** Accepted. Supersedes the pull-request parts of ADR 0044 (staging's deploy and production's promotion pull requests kept on 2026-11-16, Dependabot's updates) and of ADR 0046 ("Promotion"), and ADR 0048's pull-request scan baseline, which now judges Renovate's branches.
- **Date:** 2026-12-02

## Context

IdleO has one developer. Since ADR 0044's amendment of 2026-11-16 every change is pushed straight to main, but pull requests stayed in three places:

- The staging deploy was a pull request the images workflow opened as the deploy app and merged by itself once its checks passed. It ran the same push suites a second time, took about 15 minutes, and often went stale: #270 and #272 were closed as superseded on 2026-12-01.
- Production's promotion was a pull request a person merged.
- Dependabot and Renovate opened dependency pull requests. Ten of Dependabot's were open on 2026-12-02, some for weeks, each waiting for someone to read and merge it.

None of these adds a second pair of eyes, because there is no second person. What they add is a second set of runs and a queue of things to click.

## Decision

Pull requests go entirely. What still gates each environment:

**Staging only ever gets a build whose push suites passed.** The images workflow's last job, "deploy to staging", does the following:

- It pins main's newest build in `deploy/clusters/staging/idleo/release.yaml` (`scripts/deploy/release.py`) and verifies every image's and the chart's signature, bill of materials and provenance (`verify-release.sh`).
- It then waits, up to an hour, for main's push suites (`scripts/deploy/suites-passed.py`). Every workflow that a push to main ran on that commit, or on any commit since staging's current release, is judged by its newest run there, and each must have succeeded.
- One that failed stops the deploy and turns the job red. One that was cancelled was restarted by a newer push, whose own deploy follows. The images workflow itself isn't judged: its build is the release, published only after its scan passed.
- Then it commits "deploy <sha> to staging" straight to main as the deploy app (`scripts/deploy/commit-release.sh`), rebasing and retrying if main moved, never forcing.
- The concurrency group `deploy-staging` keeps only the newest build deploying.

**Production changes only when the product owner asks.** `promote.yml` stays `workflow_dispatch` only and needs `confirm=production`:

```bash
gh workflow run promote.yml -f confirm=production
```

It copies staging's exact pins (commit, chart and image digests) into production's release and verifies every signature again. It refuses if staging's build didn't pass its push suites (the same script, judged since production's release), or if production already pins it. Then it commits "promote <sha> to production" to main as the deploy app.

**Only the workflows write a `release.yaml`.** Nobody deploys by hand. Rolling back is reverting the workflow's commit, which brings back the pins it replaced, and Flux applies them as a canary.

**Images stay signed and pinned by digest.** Flux and Kyverno still verify them in the cluster (ADR 0046, ADR 0048). **Nothing force-pushes main.**

**Dependency updates.** Renovate takes over every ecosystem Dependabot had, plus the cluster's vendors, in `.github/renovate.json5`:

- It runs every two hours as the deploy app.
- New updates come Monday mornings, one branch per ecosystem, after a 7-day wait. Security updates come at any run, with no wait (advisories from OSV).
- Minor, patch, digest and security updates use `automergeType: "branch"`. Renovate pushes a `renovate/` branch, the push suites run on it (each fast suite's `push` trigger names `renovate/**`), and once every check has passed it merges the branch into main by itself, as a fast-forward. Main's suites then run, and staging deploys it as above.
- A branch whose checks fail stays, and the dependency dashboard (an issue) lists it.
- **Major updates never merge by themselves.** They wait on the dashboard until they're ticked there, and their branch is then merged by hand once its checks pass.
- `prCreation: "approval"` keeps Renovate from opening a pull request for anything.
- Dependabot's version updates (`.github/dependabot.yml`) and its security-update pull requests are off. Its alerts stay on.

The images workflow scans a Renovate branch's images against main's last scan (ADR 0048's baseline, which pull requests had). The proto workflow checks a push to main for breaking changes against the commit before it.

**The deploy app's permissions.** The app already writes contents. For Renovate it needs four more permissions on the installation:

- Workflows (write), to update actions;
- Checks (read) and Commit statuses (read and write), to see that a branch is green;
- Issues (write), for the dashboard.

It keeps Pull requests only to read them.

## Alternatives considered

- **Keep the deploy pull request, merged by itself.** It ran every push suite a second time on a commit that changes one file, and it went stale whenever a newer build came before its checks finished. Waiting for the suites on the build's own commit proves the same thing once.
- **GitHub's auto-merge on Renovate's pull requests.** It needs required checks, which main doesn't have (ADR 0044), and it is still a pull request.
- **Dependabot with auto-merge.** Dependabot can't merge without a pull request, and it doesn't read Flux's manifests or images inside Helm values, so Renovate was needed anyway (ADR 0048). One tool is simpler than two.
- **Flux's image automation for staging.** It would commit from the cluster with a write token held there, and it would deploy without knowing whether the push suites passed.

## Consequences

- A change reaches staging when its push suites finish (about 15 minutes for the control plane's), with one commit and no second run of every check.
- Production moves only by the one confirmed command, and git still says what each environment runs.
- A dependency update reaches main without anyone reading it, if its suites pass. The suites, the 7-day wait, the nightly long suites and the scans stand in for the review. A bad minor release is found by them or not at all, the same as with any push.
- Renovate rewrites its own `renovate/` branches when it rebases them. It never touches main except by a fast-forward merge.
- If a second developer joins, or at go-live (S5), this can be reversed: pull requests with required checks come back (ADR 0044), deploys and promotions become pull requests again (the images and promote workflows), and Renovate's `prCreation` goes back to its default.
- Open question: whether a dependency update that only a long suite would catch (the browser run, e2e) needs that suite on its branch before it merges.
