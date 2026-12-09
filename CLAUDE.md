# GPU Rental Platform: project memory for Claude Code

## How we work
Read docs/WORKFLOW.md before every task. You are the builder: build, run the checks, commit, and report in the format the prompt asks for. Prompts are kept private: the next one is in `private/next-prompts/`, and a used one moves to `private/prompts-done/` (git-ignored), never into `docs/`.

## What we are building
A peer-to-peer GPU marketplace for the world, open in India first (ADR 0066). Hosts (people with RTX gaming laptops and desktops) rent out GPU time by the minute; renters (students, developers, small startups) run AI jobs on them. Cloud gaming comes later, and only for legally cleared titles. The plan and the technical design are kept in a separate private repo; the rules below and the ADRs in docs/decisions/ are the public record.

## Current phase
Phase 1 (compute core: batch jobs end to end, built to production standard; free credits until the company and payment partner exist). Phase 0's hardware runs wait for a borrowed Windows RTX laptop; Phase 1 work that needs no GPU goes ahead now. The web app is built in rounds, each reviewed by the product owner before the next: foundations and the renter's home first, then booking, then the host side.
Do NOT build yet: live payments or payouts (Razorpay's and RazorpayX's live modes; test mode is built, ADR 0039, ADR 0040), gaming runtime, notebooks or endpoints, multi-region.

## Architecture rules (never break these)
1. Nothing at home is exposed: agents dial out over gRPC with TLS; host services listen only on the overlay network.
2. Every session is a lease: batch 2 minutes, endpoint and game 10 minutes, renewed every 30 seconds, never longer than the renter's reserved credit. An agent stops work when its lease lapses.
3. Database first, then side effects: commit the state change and an outbox row in one transaction, then send messages.
4. Everything is idempotent: commands carry a command_id; APIs that create things take an Idempotency-Key header.
5. Two witnesses for money: bill a minute only if the agent reported it AND the control plane saw the lease alive.
6. Least privilege: containers run non-root, read-only root, no host mounts, all capabilities dropped, LAN egress blocked.
7. Reuse proven open source for hard problems: Tailscale/Headscale, Sunshine/Moonlight, Docker, Pingora.
8. Compatible by default: .proto changes are additive only; the control plane supports the last three agent releases.

## Quality bar
We are building the final product, not an MVP (ADR 0006). Every piece meets this bar from the start:
- No temporary hacks or dead features.
- Tests: unit, integration (Testcontainers), contract and end-to-end, plus failure drills.
- Security: mTLS, short-lived tokens, secrets never in code, signed releases, rate limits.
- Data: Flyway migrations and restore-tested backups.
- Operations: metrics, logs and traces, with an alert and a runbook for every user-facing failure.
- Delivery: CI on every change, staging, one-click deploy and rollback.
- Web app: a real design system, accessible and mobile-friendly, with proper loading, error and empty states.

## Rules that hold everywhere
The full rules, area by area, are in [docs/reference/conventions.md](docs/reference/conventions.md); read the section for the area you change. Commands: [docs/reference/commands.md](docs/reference/commands.md).
- Money is whole minor units of a currency (Java: the shared kernel's `Money`, and `Paise` for INR; Rust i64; SQL bigint with a `currency` beside it), never floating point; a price is an hour's (`HourlyPrice`); only a locked quote converts (ADR 0066). Money moves only through billing's `Ledger.post` (balanced, append-only, idempotent by txn_id). A minute is charged only when both witnesses saw it (ADR 0017). See "The ledger" and "Charging".
- Countries (ADR 0066): what differs by country is asked of `Markets`, `AccountProfiles` or the market's provider, never written into a module. India is open and every other country is off; a sanctioned one never opens; a sanctions match holds payouts for an admin and never bans. See "Countries".
- Languages (ADR 0066): English is written in the code and translated at the last step before a person reads it; a language is one file, `locales/<language>.json` (`scripts/words.py` collects the sentences). Times are shown in the account's time zone, layout uses logical sides (start, end), and the legal pages are `docs/site/legal/<set>/`. See "Languages and time".
- IDs are UUIDv7; times are UTC; every "now" comes from an injected clock, never an agent's.
- One Spring Modulith module per bounded context; modules talk only through public APIs or events and never read another module's tables. One schema per module; Flyway owns all DDL and every migration names its schema. Persistence is Spring Data JDBC, no JPA.
- Expand and contract (ADR 0046): a migration must work with its release and the one before (it runs before the canary, while the old one serves). Add any time; drop, rename or change a type only in a later release, with a `-- contract: <reason>, safe since <version>` line (`scripts/checks/migrations.sh`). The agent protocol must work with both versions too.
- Nobody deploys by hand (ADR 0046, ADR 0064): Flux applies `deploy/clusters/<env>`; every push to main deploys itself: once its push suites pass, the images workflow commits "deploy <sha>", staging's and production's `idleo/release.yaml` together (pinned by digest), and Flagger's canary rolls back a bad release by itself. Only that workflow writes a `release.yaml`. Secrets under `deploy/` are SOPS files only, never plain. See docs/runbooks/deploying.md.
- API errors only as `ApiProblem.of(Problem.X, detail)` from the catalog; another person's resource is `not-found`, never 403.
- Development-only behaviour is a setting, never a code path, and every new one goes into `ProductionSettingsGuard`.
- Keeping a new kind of personal data updates docs/reference/personal-data-map.md in the same commit (ADR 0037).
- Renters' own images (ADR 0042): checked by `scanner/` before they reach a host; every verdict is the control plane's `ImageJudge`; a check that doesn't finish is never a pass. See "Renters' own images".
- Agent (Rust): `#![forbid(unsafe_code)]` except agent-windows; leases count on `LeaseClock`; never fall back to fake telemetry silently. `.proto` changes are additive; generated code is never committed. Windows app, runner, sandbox and release rules: "The Windows app", "The container runner".
- Web app (ADR 0058): one `web/` workspace, a build per site (`src/sites/`): the renter app (app.idleo.in), the host site (host.idleo.in) and the admin site (admin.idleo.in, the console at `/admin/`), beside the website (idleo.in); no site has another's screens or code (`scripts/site-modules.ts`), and a link into another site is its whole address. The website's motion (home, Rent, Earn: three.js, GSAP, Lenis) is a build of its own, `src/motion/` by `vite.motion.config.ts` (ADR 0063), served from `/site-assets/motion/` and loaded after first paint; the pages are whole without it, and the site bundle's 60 KB doesn't count it. Every screen has loading, empty, error and stale states; money only through `formatMoney`; colours and sizes only from design tokens; sign-in SDKs only in `web/src/auth/`. The performance and accessibility budgets (web/README.md) are never loosened without the product owner's say: stop and report with numbers. See "Web app".
- Windows app (ADR 0061): the host's settings are stored and enforced by the agent, never only in a window; the IdleO window and setup share `agent/brand`'s design; every setup failure is a `Problem` with plain words and one button; `IdleO-Setup-Demo.exe` is handed no machine; diagnostics never hold a key. The Windows CI job builds the programs, tests the logic and starts the demo with `--smoke`.
- Cluster (ADR 0048): every namespace we own enforces Pod Security "restricted" and denies traffic by default; every image is pinned, on the allowed list, and ours signed; no pod of ours has a token. A new connection or image is a reviewed rule with a test. See "Cluster security".
- Sign-in (ADR 0068): Google, an email link and a phone code (renter app only for now, never admin; the host site links there to change ways in), one account per person with every way in linked by proof, never merged; a number comes only from the token, money needs a verified email, removing or changing a way in needs a permit after a fresh sign-in, and every sign-out is `tokens_valid_after`. See "Sign-in and ways in".
- Admin console (ADR 0051): every `/admin/` endpoint declares its permission with `@RequiresPermission`, or the control plane refuses to start; every response goes through the one `PersonalDataMask`; every POST takes an Idempotency-Key and every write to a record its version in If-Match (`AdminSafeWrites`); gated actions go through the one `Approvals` engine, and stopping something is never gated. See "Admin access and control".
- Work queues (ADR 0053): waiting work is a module's `WorkQueue` bean; every admin list is on `AdminListing` (a test fails otherwise); money and enforcement beyond a warning are never bulk; the admin who enforced can't decide its appeal while another can. See "Work queues".
- Flags (ADR 0056): a kill switch is a kernel `Flag`, enforced on the server where its action happens through `Flags`, never only in the app, never stopping a running session, each with a test marked `@TestFlags.Enforces`; maintenance mode refuses every `/v1` write but the `@OpenDuringMaintenance` handlers. See "Flags and maintenance mode".
- Razorpay and RazorpayX are test mode only (ADRs 0039, 0040).
- What the product owner runs by hand uses the real services (ADR 0067): `./start.sh --real`, the `real` profile, never a silent fallback to a fake. Fakes are for CI, e2e and plain `./start.sh`. A development stack on a real service has its free plan's limit in code, or it doesn't start (`ProductionSettingsGuard`); a new service adds its limit, its check in `scripts/real/check.py` and its section in docs/runbooks/real-services.md.
- Tests: JUnit 5 and Testcontainers for Java, cargo test for Rust, vitest for the web app. No new tests unless asked, except a unit test with a fix in money, billing, security or sign-in (Pushing to main, rule 5).
- Secrets never go in code or git; use a gitignored .env locally. Never ask for passwords or keys.
- Real personal data lives only in the gitignored private/ folder, never in commits, fixtures or tests.
- Sunshine and Moonlight are GPL-3.0: never copy their code into this repo.

## Commits
- One line, plainly human, lowercase, no trailing period. Example: "add heartbeat handling to the agent gateway".
- Never add Co-authored-by trailers, "Generated with" lines or session links. Attribution is off in .claude/settings.json; leave it off.
- Use the git identity already configured on this machine. Never change git config.
- Never mention phases, steps or prompts in a commit message. Say what changed.
- Prompt files are never committed: they stay in `private/` (git-ignored). They are named by topic (for example `identity-sign-in.md`), not by phase or step.

## Pushing to main (ADR 0044, ADR 0064)
One developer, pre-launch, one path: commit and push straight to main. Main is the only branch; there are no required checks, and the ruleset keeps only what protects history: **never force-push, never delete main or its tags**. Commit-message rules above still hold.
1. **Before each push, only the fast checks on what changed:** `scripts/check-changed.sh --fast`. It runs types, lint and the unit tests of the touched modules (no e2e, browser, Lighthouse, k8s, gitops, security, drill, distro, images, ops, audit or build) and should finish in a few minutes. Nothing slower runs locally unless the product owner asks; `scripts/check-all.sh` stays for a doubt only a full local run settles.
2. **CI on a push to main runs only the fast suites:** lint, types, unit tests, the builds, CodeQL and gitleaks (and the server's images; once every push suite on a commit passes, the images workflow deploys it to staging and production). The long suites (end-to-end, web browser with Lighthouse, k8s, gitops, security, failover, and the weekly load test) run **at night only**: never start one by day unless the product owner asks; the hostile tests stay weekly, the image scan nightly. No bot updates dependencies: they move in ordinary rounds when the nightly scan or `pnpm audit` flags something (GitHub's vulnerability alerts are only notifications).
3. **Start of every session: read last night's long suites on main** (`scripts/nightly-status.sh`). If any is red, fix that first and tell the product owner before anything else. A red fast suite on main is fixed before anything else too.
4. **Only green builds deploy, and nobody deploys by hand:** a build whose push suites didn't all pass is never pinned; rolling back is reverting its "deploy" commit.
5. **No new tests, harnesses, audits or measurement reports unless asked**, except a unit test when fixing a bug in money, billing, security or sign-in.
6. Never weaken a check or the ruleset to get a push through: stop and report. A new workflow that should run on every push has a `push:` trigger on main; one that is long has a nightly `schedule:` and `workflow_dispatch:` and reports through `.github/actions/report-suite` (ADR 0050).
We go back to branches with required checks at go-live (S5) or when a second developer joins (ADR 0044, ADR 0064).

## Working rules
- Measure before fixing a performance problem, and report numbers, not impressions; no new measurement reports, audits or harnesses unless asked.
- One implementation per rule. Do not build features that nothing calls.
- If the prompt file already contains the plan and its decisions, start without asking. Stop only for decisions it doesn't settle.
- Never hide a failure: run every check with `set -o pipefail` or without a pipe, and quote each suite's exit status in a report. `check-changed.sh` and `check-all.sh` end with one line per suite, `PASS` or `FAIL (exit N)`, and exit non-zero if any failed.
- Before a push, run `scripts/check-changed.sh --fast`; CI runs the fast suites on the push and the long ones nightly. scripts/check-all.sh stays for a doubt only a full local run settles. Read a suite's log only when it fails.
- Record significant decisions as ADRs in docs/decisions/ using 0000-template.md.
- Update this file, and the detail in docs/reference/, when commands, layout or conventions change.

## Checks
- `scripts/check-changed.sh`: only the suites the files changed since origin/main touch (`--list` shows which); `--fast` is the one to run before every push (ADR 0044): types, lint and the unit tests of what changed, a few minutes. `scripts/check-all.sh`: every suite. Both print one line per suite, keep the whole output in `private/logs/<date-time>/<suite>.log` and show a failed suite's last 40 lines; `--verbose` prints everything. The path-to-suite map is `scripts/lib/suites.sh`.
- Suites: agent, cli, scanner, control-plane, ops, drill (the restore drill, on the Mac's cluster), proto, distro, images, sdk, web, deploy, workflows (actionlint and zizmor), web-browser, e2e, k8s, gitops, security. Change a check in scripts/checks/<suite>.sh, once; CI calls the same scripts.
- CI is free for this public repository: a push to main runs the fast suites, and the long ones (e2e, web browser with Lighthouse, k8s, gitops, security, failover, the sweep: every page and control of the four sites, `sweep.yml`, and the money races: control-plane tests tagged `race`, `races.yml`) run every night and on demand. `scripts/nightly-status.sh` reads the last night's results: run it first thing in a session.
- Control plane: `./mvnw verify` from control-plane/ (`./mvnw spotless:apply` fixes formatting). Everything else: docs/reference/commands.md.
- `deploy/helm/idleo/`: the one Helm chart for the server side, on k3s (ADR 0045); `deploy/k3s/`: k3s's own settings. `deploy/flux/` (Flux, pinned), `deploy/infrastructure/` (Kyverno, the priority classes, cert-manager, CloudNativePG and its backup plugin, Flagger, Prometheus), `deploy/policies/` (what every cluster admits: pinned, allowed and signed images, no privileged pods; ADR 0048), `deploy/apps/idleo/` (the HelmRelease) and `deploy/clusters/<env>/` (what each cluster's Flux applies, its SOPS Secrets and its pinned `idleo/release.yaml`) are GitOps (ADR 0046). `scripts/checks/deploy.sh` checks every Secret is encrypted, builds each cluster as Flux does, lints, kubeconforms and unit-tests the chart, and runs kyverno test on staging's and production's policies (never the Mac's exception). `deploy/k3s/server/` is the server's k3s configuration (S5): secrets encrypted at rest, the audit log, Pod Security's default, CIS hardening.
- `scripts/k8s/`: the Mac's k3d cluster: `up.sh` (plain Helm) or `up.sh --gitops` (Flux, from GitHub: push first), `smoke.sh`, `canary-test.sh` (the gitops suite), `failover-test.sh` (losing one of anything, ADR 0047; nightly in CI), `security-test.sh` (the security suite: attacks from a broken-into pod, ADR 0048), `kube-bench.sh` (the k3s CIS benchmark), `status.sh`, `down.sh`, `ops.sh` (an operator command as a pod), `secrets.sh` (the local SOPS Secrets; needs `private/k8s/age/local.agekey`) (docs/runbooks/kubernetes.md).
- `scripts/deploy/`: `release.py` (an environment's pinned release), `verify-release.sh`, `suites-passed.py` (whether a build passed its push suites: the gate before it deploys), `commit-release.sh` (both releases committed to main as the deploy app), `age-key.sh` (an environment's age key).
- `.github/workflows/scan.yml` runs Trivy every night on what staging and production pin and on a cluster from main (`scripts/images/scan-deployed.sh`); a vendor's accepted finding is a scoped entry in `scripts/images/trivyignore.yaml` with a reason and an expiry at most 60 days away, never one on ours, and a red night opens a ticket (`ops/alerts/security.yaml`); a finding on main's images a week old pages. `.github/workflows/budgets.yml` runs the console's budgets on seeded data every week (ADR 0052). Every long suite reports the same way (ADR 0050): `.github/actions/report-suite` on main or on its schedule, a ticket when it's red or silent (`ops/alerts/long-suites.yaml`). The signature policies are written by `scripts/deploy/signed-policies.py`, never by hand. `.github/workflows/images.yml` builds, scans (`scripts/images/scan-gate.py`: every fixable CRITICAL/HIGH finding fails; ADR 0048), signs and attests the server's images (`control-plane/Dockerfile`, `web/Dockerfile`, `scanner/`; the database's is CloudNativePG's) and the chart, and on main, once its push suites pass, commits the build to staging and production in one "deploy <sha>" commit; `gitops.yml` runs the canary test. `scripts/images/verify.sh <image>` checks one image.
