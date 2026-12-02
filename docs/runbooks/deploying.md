# Deploying

Nobody deploys by hand (ADR 0046). Flux keeps each cluster as its folder of `main` says (`deploy/clusters/<env>`), and every release is pinned by digest in that folder's `idleo/release.yaml`. A deploy is a workflow's commit to main that changes that one file, with no pull request (ADR 0064): only the images and promote workflows write it. This runbook covers how a change gets to staging and production, promoting, rolling back, a failed canary, and the secrets. The Mac's cluster is kubernetes.md.

## How a change reaches staging

1. A commit reaches `main`: a push, or a Renovate branch merged by itself.
2. The images workflow (`.github/workflows/images.yml`) builds, scans and publishes the three images and the chart for that commit, each signed with cosign keyless.
3. Its last job, "deploy to staging", writes the commit's digests into `deploy/clusters/staging/idleo/release.yaml` (`scripts/deploy/release.py write staging <commit>`). It then verifies every one with `scripts/deploy/verify-release.sh`: each image's signature, bill of materials and provenance, and the chart's signature.
4. It waits, up to an hour, for main's push suites (`scripts/deploy/suites-passed.py <commit> --since <staging's release>`). Every workflow a push to main ran, on this commit or any since staging's release, is judged by its newest run there.
   - Each must have succeeded. One that failed stops the deploy and turns the job red ("not deployed: a push suite … didn't pass"). Fix the cause on main, and the next commit deploys, or re-run the failed job once the suite is green.
   - One that was cancelled was restarted by a newer push, whose own run deploys.
5. Only the newest commit deploys. The job is in one concurrency group, `deploy-staging`, so a newer commit's deploy cancels an older one still waiting. A run whose commit main has already passed deploys the newer build instead when it's published and verifies. Otherwise it stops and leaves it to the newer commit's own run.
6. It commits **"deploy <short sha> to staging"** on main's newest commit, as the deploy app (`scripts/deploy/commit-release.sh`). If main moved meanwhile, it rebases and pushes again, up to five times, never forcing. A push with the app's token starts main's push suites, as a person's does; the images workflow ignores a commit that changes only `deploy/clusters/`, so a deploy never builds and deploys again.
7. Flux sees the new commit within 2 minutes. It applies the release: the migration Job first, then Flagger's canary of the control plane, while the web, scanner and database roll as usual.

Watch it on the server with `kubectl -n flux-system get kustomizations` and `kubectl -n idleo get canary -w`. The commit's status on GitHub shows each Kustomization's outcome (Flux's notification controller).

To see whether a build would pass the gate without deploying it, run the same check from a laptop: `scripts/deploy/suites-passed.py <commit> [--since <commit>]` (exit 0 passed, 1 failed or still running, 2 cancelled by a newer push).

## Promoting staging to production

Production changes only when the product owner asks.

1. Run:

   ```bash
   gh workflow run promote.yml -f confirm=production
   ```

   Anything but `production` in `confirm` is refused.
2. The workflow refuses if production already pins staging's build. It also refuses if staging's build didn't pass its push suites (the same check, judged since production's release).
3. It copies staging's exact pins (the commit, the chart's and every image's digest) into production's release, verifies every signature again, and writes the commits between the two releases into the run's summary.
4. It commits **"promote <short sha> to production"** to main as the deploy app.
5. Flux applies it. The control plane goes out as a canary: 10%, 25%, 50%, then 100% of the API's traffic, two minutes a step, about ten minutes in all.
   - Each step checks three things: the share of 5xx stays below 1%, p95 latency stays below 800 ms, and session starts aren't more than 10 points down.
   - A failed check halts it at once, and the next step, within 2 minutes, rolls it back (see "A failed canary").

The migration Job runs before the canary, so the release before keeps serving on the new schema. That is why every migration must work with both releases (expand and contract below).

## Rolling back

Revert the workflow's commit that deployed the release (`git revert <sha>` of "promote … to production" or "deploy … to staging"), then push it to main. That brings back exactly the pins the workflow replaced, which it had verified. Flux applies the release before as a canary of its own, so going back takes the same ten minutes as going forward. The database isn't rolled back: its migrations stay. Under expand and contract, the release before works with them.

A canary that fails is rolled back by Flagger by itself. Still revert its commit, so git says what runs again.

Never `kubectl edit` or `helm upgrade` a cluster by hand: Flux puts back whatever git says within its interval, and the change leaves no record.

## A failed canary

CanaryFailed pages (alerts.md, "Canary failed"), and the release's commit status on GitHub goes to failed. To see why:

```sh
kubectl -n idleo describe canary idleo-control-plane           # the events name the check that failed, and its value
kubectl -n flagger-system logs deploy/flagger --since=1h
kubectl -n flux-system describe kustomization idleo             # "health check failed" with the canary's phase
```

All traffic is already back on the release before, and the canary's pods are scaled to zero. Revert the release's commit, fix the cause, and release again. If the failure came from outside the release (a database or Valkey problem shows in the primary's meters too), fix that, then release the same commit again by promoting it once more.

## Expand and contract

Every migration in a release must work with that release and the one before (`scripts/checks/migrations.sh` enforces it in the control plane's required check):

- **Add any time:** new tables, new nullable columns, columns with defaults, new indexes.
- **Drop or rename only later:** first a release stops reading the old column or table, and it reaches production. Only then can a later release's migration drop it. That migration says so in a line of its own, which the check requires for any DROP, RENAME or ALTER … TYPE:

  ```sql
  -- contract: drop sessions.old_label, unread since the release that read display_name, safe since 1a2b3c4
  ```

The migrations up to V61 predate the rule and are left as they are (never edit an applied migration).

## Secrets

Each environment's Secrets are SOPS files under `deploy/clusters/<env>/secrets/<namespace>/`. Their `data` and `stringData` are encrypted for that environment's age key (`.sops.yaml`), and Flux decrypts them in the cluster with the private key it holds as the Secret `flux-system/sops-age`. Install `sops` and `age` (`brew install sops age`). The deploy check refuses any Secret under `deploy/` that isn't encrypted for its environment's key.

**An environment's key** (staging and production, with the server):

```sh
scripts/deploy/age-key.sh production
```

It writes the key to `private/age/production.agekey` and puts its public half in `.sops.yaml` (commit that). It prints only the public half. Then:

1. Put the file's contents in the password manager.
2. Load it into the cluster: `kubectl -n flux-system create secret generic sops-age --from-file=age.agekey=private/age/production.agekey`.
3. Delete the file: `rm private/age/production.agekey`.

The private half is never committed, pasted into chat or put in GitHub's secrets.

**Adding a secret.** Write the Secret manifest with its plain values in a file that is not in the repository, encrypt it into place, and list it in its folder's `kustomization.yaml`:

```sh
kubectl create secret generic idleo-control-plane --namespace idleo --from-env-file=/path/outside/the/repo.env \
  --dry-run=client -o yaml > /tmp/idleo-control-plane.yaml
sops encrypt --filename-override deploy/clusters/production/secrets/idleo/control-plane.yaml \
  /tmp/idleo-control-plane.yaml > deploy/clusters/production/secrets/idleo/control-plane.yaml
rm /tmp/idleo-control-plane.yaml
```

**Changing a value.** `sops edit deploy/clusters/production/secrets/idleo/control-plane.yaml` needs the environment's private key on the machine (from the password manager, into a file named by `SOPS_AGE_KEY_FILE`; delete it afterwards). Commit and push it to main, and Flux applies it. Pods that read the Secret as environment variables need a restart to see it: `kubectl -n idleo rollout restart deploy/idleo-control-plane-primary`.

**Rotating the key** (yearly, or when someone who had it leaves): get the old key into a file, run `scripts/deploy/age-key.sh <env> --rotate`, and commit `.sops.yaml` and the re-encrypted files. Replace `sops-age` in the cluster with the new key, store the new key in the password manager, and delete both files.

**If a private age key leaks,** everything ever encrypted for it is readable by whoever has it, including every past version in git's history:

1. Rotate the key at once (above), so new values aren't readable with the old one.
2. Change **every** value that environment's Secrets hold: the database passwords, the backups' R2 token, the signing and sealing keys (deployment.md says what changing each means), the Razorpay and RazorpayX keys, the Grafana Cloud and GitHub tokens. Re-encrypt each one.
3. Treat it as a breach if any of those keys could reach personal data (breach.md).

What each environment's Secrets hold:

| Secret | Namespace | What |
| --- | --- | --- |
| `idleo-database-migration` | idleo | `kubernetes.io/basic-auth`: `username` `idleo_migration` and its `password` (CloudNativePG's managed role, ADR 0047) |
| `idleo-database-application` | idleo | `kubernetes.io/basic-auth`: `username` `idleo_app` and its `password` |
| `idleo-backup-storage` | idleo | `ACCESS_KEY_ID` and `ACCESS_SECRET_KEY`: an R2 API token with Object Read & Write on the backups bucket only (backups.md) |
| `r2-backups` | flux-system | `R2_BACKUPS_ENDPOINT` (`https://<account id>.r2.cloudflarestorage.com`) and `R2_BACKUPS_BUCKET`, which Flux substitutes into the release's values |
| `idleo-control-plane` | idleo | The control plane's keys and the agents' CA (deployment.md lists them) |
| `grafana-cloud-metrics` | flux-system | `GRAFANA_CLOUD_PROMETHEUS_URL` and `_USER`, which Flux substitutes into Prometheus's remote write |
| `grafana-cloud-metrics` | monitoring | `GRAFANA_CLOUD_PROMETHEUS_TOKEN`, a Grafana Cloud token that may only write metrics |
| `github-commit-status` | flux-system | `token`: a fine-grained GitHub token for this repository with "Commit statuses: write" and nothing else |

## The deploy app

The releases and Renovate's branches are pushed by a GitHub App installed on this repository alone (ADR 0064). The workflows take a one-run token from it (`actions/create-github-app-token`), asking only for what each needs:
- the images and promote workflows ask for Contents: write;
- Renovate asks for Contents and Workflows: write, Checks: read, Commit statuses: write, Issues: write and Pull requests: read.

A push with its token starts the push suites, as a person's does; one with GitHub Actions' own token would start none. The app's client ID (in its settings, under About) is the repository variable `DEPLOY_APP_CLIENT_ID`, and its private key is the secret `DEPLOY_APP_PRIVATE_KEY`.

If a job fails with "The permissions requested are not granted to this installation", the app lacks one of those permissions. Add it in the app's settings (Permissions & events), then accept it on the installation (Settings → GitHub Apps → the app → Review request). If a job fails with "Bad credentials" or "not installed", check that the app is still installed on the repository and that its key hasn't been revoked. To rotate the key, generate a new one in the app's settings, replace the secret, then delete the old key.

## Bootstrapping a server's Flux (S5)

Once the server runs k3s, with the environment's key made:

```sh
kubectl apply --server-side -k deploy/flux
kubectl -n flux-system create secret generic sops-age --from-file=age.agekey=private/age/<env>.agekey
kubectl apply -f deploy/clusters/<env>/flux-system/sync.yaml
```

From then on Flux follows `main` and keeps itself up to date. An upgrade of Flux is Renovate's cluster-vendors branch, or a commit that changes `deploy/flux` (its kustomization says how to export the new release).

## Going live (S5)

Once production's server serves and its control plane's metrics reach Grafana Cloud (Explore → Metrics shows `jvm_memory_used_bytes{job="control-plane"}`):

1. **Unmute production's alerts.** Until now `ops/grafana/apply-rules.sh` has muted every `env: production` rule, since there was no server to watch (docs/runbooks/monitoring.md, "Before go-live"). With a token made for the run, as that runbook says, run `PRE_LAUNCH=off GRAFANA_URL=… ALERTS_TO=… ops/grafana/apply-rules.sh --test`. It should say "PRE_LAUNCH off: every rule live", and Alerting → Notification policies should show no mute timing. Then delete the token.
2. **Check nothing is firing that shouldn't.** Alerting → Alert rules, *IdleO pages*: every rule Normal. A rule still firing is a real problem on the new server: its runbook section says what to do.
3. **Prove a page reaches you.** Stop the control plane for 5 minutes (monitoring.md, "Test it"): `ControlPlaneSilent` should email within about 4 minutes, and say resolved once it's back.
