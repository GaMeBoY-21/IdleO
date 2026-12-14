# 0044. Repository protections, and how we push

- **Status:** Accepted. How we push is now ADR 0064 (one path: push to main, which deploys itself); the scanning, workflow, supply-chain and runner decisions below stand.
- **Date:** 2026-10-29 (amended 2026-11-16 and 2026-12-03)

## Context

The repository is public (all rights reserved, published for transparency), and GitHub's protections for public repositories cost nothing. Until now every round was committed on main, checked on the Mac with `scripts/check-all.sh` and pushed once, because CI minutes were short. That is no longer the constraint, and a single person pushing straight to main has no safety net if a check was skipped, a secret slipped into a commit, or an action or dependency changed underneath us.

## Decision

**Scanning.** CodeQL (`.github/workflows/codeql.yml`, `security-extended` queries) for Java/Kotlin, JavaScript/TypeScript, Python and Rust, on pushes to main and weekly, with source analysis and no build. gitleaks runs on every push with the repository's `.gitleaks.toml` (`gitleaks.yml`, the image pinned by digest, the same file `scripts/go-public/verify.sh` uses). GitHub's secret scanning and push protection, its vulnerability alerts (notifications only, ADR 0064), and private vulnerability reporting (what `SECURITY.md` points to) are on.

**Updates.** No bot updates dependencies (ADR 0064). They move in ordinary rounds, pushed to main like any change, when the nightly scan or `pnpm audit` flags something. Some pins move only with something else and are bumped by their own scripts: the sealed Linux image and the job image (their bump scripts keep digests and versions in step), the hostile test's and GPU check's Ubuntu (the same digest as the distribution's), the `rust` base image (`rust-toolchain.toml` pins the compiler), PostgreSQL's major version, and test fixtures.

**Workflows.** Every workflow has top-level `permissions: contents: read`; a job asks for more only where it needs it (CodeQL and Scorecard `security-events: write`, the browser run `actions: read`, the release job its three). Every third-party action is pinned to a full commit SHA with its version in a comment, and the repository setting that refuses an unpinned action is on. No workflow uses `workflow_run`, and every one runs only on pushes to main, its schedule or by hand. Superseded runs on a branch are cancelled.

**Supply chain.** OpenSSF Scorecard (`scorecard.yml`, weekly and on pushes to main) publishes its result, and README shows the badge. A real release writes CycloneDX bills of materials (`scripts/release/sbom.py`): the crates the Windows programs are built from, and the Linux image's Ubuntu packages and runner. `publish.sh` uploads them to the release feed beside the files. The release workflow (`release.yml`, run by hand after `publish.sh`) holds no key: it reads the public feed, checks the signed manifest with the committed release key and each file's SHA-256, makes a build provenance attestation for the setup program, the app zip, each program in it and the Linux image tarball, and attaches the manifest and the bills of materials to a GitHub release.

**Main.** A repository ruleset on `main` refuses force pushes and deletion. Main is the only branch (ADR 0064). There are no required checks and no required reviewers: one person works here. The fast suites run on every push and the long suites every night. `CONTRIBUTING.md` says outside contributions aren't accepted.

## Alternatives considered

- **Squashing a round into one commit.** It would hide the commit-by-commit history the commit rules are written for. Each commit is pushed as it is, on a linear main.
- **Required long suites.** The web browser run takes about an hour and has failed on hosted-runner timing, not on defects; gating on it would block every push on a runner's mood. They run every night and are read the next morning. Web browser and e2e run as parallel jobs behind one check each (`web browser`, `agent-online`): web browser when `web/` changes, e2e when the app, the control plane or the agent does.
- **Attesting binaries built in CI.** The Windows programs are cross-built and Authenticode-signed on the product owner's machine, with a key that must not be in CI. The attestation therefore says which workflow run and commit vouched for those exact, signature-checked bytes; it does not say CI built them.
- **A bill of materials from `cargo-cyclonedx` and `syft`.** More fields, but two more tools to install and trust on the release machine. `sbom.py` reads `cargo metadata --locked` and the package list `build-distro.sh` already writes.

## Consequences

- A failing check on main is fixed on main, first; it also stops that build deploying (ADR 0064).
- A bump that breaks a pin that must move in step (a digest also written in a Java test, for example) shows up in the push suites of the round that made it.
- The first release after this needs the repository variable `IDLEO_RELEASE_FEED_URL` and a committed `release.pub`.
- The Linux image's bill of materials lists packages and the runner's crates, not what the job image (pulled at run time) contains; that image is scanned on its own (ADR 0042).
- Open question: whether the attested exes should one day be built in CI and signed by a signing service, which would make the provenance a build provenance in the full sense.

**Runners (2026-11-06).** Every workflow pins `ubuntu-24.04`, so a change of what `ubuntu-latest` means can't break CI by itself. The weekly `next runner` workflow runs the fast suites on `ubuntu-latest`, and tells us (`NextRunnerSuiteFailing`) while moving the pin isn't safe.

## Direct to main (2026-11-16)

The product owner is the only developer and the product is pre-launch, so a branch per round, its required checks and a rebase merge cost more than they protect: a stacked set of branches could not even be merged by rebase, and the long suites kept blocking work on a runner's mood. From now on:

1. **Straight to main.** Commit and push straight to main, with the commit rules unchanged. The ruleset on main no longer requires a branch, a merge method or any check; it still refuses **force pushes and deletion**, and they are never worked round.
2. **Before each push, only fast checks on what changed:** `scripts/check-changed.sh --fast`: types, lint and the unit tests of the touched modules (`vitest --changed`, a clean compile with its formatting and the tests of the changed classes for the control plane, with its cross-cutting tests when a change touches a migration, an endpoint, a notification kind, a site's list of pages or the personal-data map (added 2026-12-14, after a new module's tables and endpoints passed `--fast` and turned main red), `cargo fmt`, `clippy` and `cargo test --lib --bins` for the crates, `buf`, the SDK's checks, the plain-Secret check of `deploy/`). No end-to-end, browser, Lighthouse, k8s, gitops, security, restore-drill, distro, images or ops suite, no audit and no build, unless the product owner asks. It runs in about three minutes.
3. **CI on a push to main runs the fast suites only:** `control-plane verify`, `agent`, `cli`, `scanner`, `proto`, `sdk`, `web checks` (types, lint, unit tests, the builds and the first-load budget), `deploy chart`, CodeQL, gitleaks and the server's images with their scan (which is how a build is deployed, ADR 0064). The long suites run **every night** and on demand, staggered through the night (UTC): `e2e` 17:23, `web` (the browser run and Lighthouse) 18:47, `k8s` 19:17, `gitops` 20:43, `scan` 21:37 (already nightly), `security` 22:29, `failover` 23:11. The hostile tests stay weekly (Mondays) as they were, and the console's budgets and the next-runner check weekly. Their alerts follow the schedule (ADR 0050): 30 hours for a nightly suite, a week and a day for a weekly one (`scripts/checks/ops.sh` checks the two agree).
4. **Every session starts with last night's long suites on main** (`scripts/nightly-status.sh`); a red one is fixed first, and the product owner is told.
5. **Deploying:** since ADR 0064, a push whose suites pass deploys itself to staging and production in one commit.
6. **No new tests, harnesses, audits or measurement reports unless asked**, except a unit test with a fix for a bug in money, billing, security or sign-in.
7. **Escalation for a red scan:** `NightlyScanRedForAWeek` (a page) fires when every nightly scan for seven days found something, because `ImageFindingOld` ages only the findings on main's own images, so a vendor's finding could stand for weeks with only the daily digest.

What was given up, knowingly: nothing now stops a push that fails a check, a secret that slips into a commit is caught after the push by gitleaks and GitHub's push protection rather than before the merge, and a long suite's regression is found the next morning rather than before it lands. The fast suites on every push, the nightly long ones and the first-thing-in-a-session read of them are what stand in for the gate.

**We go back to branches with required checks (the fast suites, restored in the ruleset) at go-live (S5), or when a second developer joins, whichever is first.**
