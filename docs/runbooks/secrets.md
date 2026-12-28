# Secrets: where each one lives, who can read it, and how to rotate it

Every secret the platform holds, in one table (ADR 0062). A secret is never in code, in git in plain text, or in a log.
In the clusters it is a SOPS file under `deploy/clusters/<env>/secrets/<namespace>/`, encrypted for that environment's
age key (ADR 0046); Flux decrypts it into a Kubernetes Secret, and only the pods named below mount it. Locally it is in
the gitignored `control-plane/.env` or `private/`.

**Who can read a cluster's secrets:** Nikki, with the environment's age key (kept in `private/k8s/age/`, made by
`scripts/deploy/age-key.sh`); Flux's kustomize-controller, which decrypts; the Kubernetes API's administrators (on the
server, `/etc/rancher/k3s/k3s.yaml`, Nikki alone); and each pod listed for its secret. No pod of ours has a service-account
token (ADR 0048), so a broken-into pod can read only what is mounted into it. k3s encrypts Secrets at rest
(`deploy/k3s/server/`).

**When to rotate:** at once when one may have leaked (a laptop lost, a log that printed it, someone who had it leaving,
`docs/runbooks/breach.md`); otherwise on the cadence in the table. Each rotation is a commit to main changing only the
environment's SOPS file (ADR 0046), except where the table says the provider's console is the first step.

## The inventory

| Secret | What it protects | Where it lives | Who reads it | Rotate | Tested |
|---|---|---|---|---|---|
| `idleo-database-application` (`idleo_app`'s password) | The control plane's database login | SOPS, `secrets/idleo/database-application.yaml` | control plane, operator commands; CloudNativePG sets the role's password from it | yearly, or at once | `scripts/k8s/rotation-test.sh`, nightly in `k8s.yml` |
| `idleo-database-migration` (`idleo_migration`'s password) | The database's owner: every table | SOPS, `database-migration.yaml` | the migration Job | yearly, or at once | same steps as the application's |
| `idleo-database-ca` | The database's CA (CloudNativePG's own) | made by CloudNativePG in the cluster | the operator; pods get `ca.crt` alone (`idleo.databaseCaVolume`) | CloudNativePG renews it | `verify-full` on every connection |
| `idleo-internal-ca`, `idleo-valkey-tls` | Valkey's TLS (`internal-tls.yaml`) | made by cert-manager in the cluster | cert-manager; Valkey its pair; pods `ca.crt` alone | cert-manager, before expiry; Valkey reloads | security suite, nightly |
| `idleo-valkey` (`password`, `previous-password`) | Valkey's one user | SOPS, `valkey.yaml` | Valkey, control plane | yearly, or at once | `docs/runbooks/valkey-password.md` |
| `idleo-control-plane`: `HOSTS_CA_ROOT_CERTIFICATE`, `HOSTS_CA_INTERMEDIATE_*` | The hosts' certificates: who may stream as a laptop | SOPS, `control-plane.yaml`; the root's key offline | control plane | intermediate every 2 years | `docs/runbooks/certificate-authority.md` |
| `idleo-control-plane`: `AGENT_GRPC_TLS_*` | The agents' endpoint's server certificate | SOPS, `control-plane.yaml` | control plane | before expiry | agents refuse an expired one (AgentGatewayTests) |
| `idleo-control-plane`: `IDENTITY_ADMIN_TOTPKEY`, `IDENTITY_INVITECODEKEY`, `PAYOUTS_PAN_KEY`, `IMAGES_REGISTRYTOKEN_KEY`, `MESSAGING_SEALKEY`, `SESSIONS_SECRETS_SEALKEY` | Admins' codes, invite-code hashes, sealed PANs, registry logins, message bodies (ADR 0079), renters' job secrets (ADR 0088) | SOPS, `control-plane.yaml` | control plane | at once only: each seals stored data (see below) | — |
| `idleo-control-plane`: `IMAGES_SCANNER_TOKEN` | The scanner's internal API | SOPS, `control-plane.yaml` | control plane, scanner | yearly, or at once | change both pods' Secret together, restart both |
| `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET` | Payments (test mode until go-live, ADR 0039) | SOPS, `control-plane.yaml` (staging, production) | control plane | yearly, or at once | below, and TopUpTests |
| `RAZORPAYX_*` (key, secret, webhook secret, account) | Payouts (test mode, ADR 0040) | SOPS, `control-plane.yaml` | control plane | yearly, or at once | the same steps as Razorpay's |
| `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, `STRIPE_CONNECT_WEBHOOK_SECRET` | Payments and payouts outside India (test mode only, ADR 0066) | SOPS, `control-plane.yaml` (staging; production refuses them) | control plane | yearly, or at once | roll each in Stripe's dashboard with an overlap, then change it here (docs/runbooks/payments.md) |
| `idleo-backup-storage` | The backups' bucket (R2) | SOPS, `backup-storage.yaml` | the database's backup sidecar | yearly, or at once | `docs/runbooks/backups.md` (restore drill) |
| Audit off-site keys (`identity.audit.offsite.*`) | The audit log's off-site copy | SOPS, `control-plane.yaml` | control plane | yearly, or at once | `docs/runbooks/audit-log.md` |
| Email (`MAIL_PASSWORD`, `NOTIFICATIONS_EMAIL_WEBHOOK_SECRET`) | Resend's SMTP and its webhooks | SOPS, `control-plane.yaml` | control plane | yearly, or at once | `docs/runbooks/email.md` |
| Identity provider admin credentials | Firebase's admin API (ADR 0009) | SOPS, `control-plane.yaml` (a file) | control plane | yearly, or at once | `docs/runbooks/identity-provider-setup.md` |
| Payer UPI pepper | Payers' UPI IDs, hashed | SOPS, `control-plane.yaml` | control plane | never by itself (`payer-upi-pepper.md`) | — |
| The environment's age key | Every SOPS file of that environment | `private/k8s/age/` on Nikki's Mac; the cluster's `sops-age` Secret | Nikki, Flux | at once only | `scripts/deploy/age-key.sh` |
| `DEPLOY_APP_PRIVATE_KEY` (GitHub) | The deploy app that commits the releases | GitHub Actions secret | `images.yml` | yearly, or at once | the next deploy |
| `GRAFANA_CLOUD_OTLP_*` (GitHub and clusters) | Sending metrics, logs and traces | GitHub Actions secret; SOPS (monitoring) | the reporters, the cluster's collector | yearly, or at once | the long suites' next report |
| `SOPS_AGE_KEY_LOCAL` (GitHub) | The local cluster's committed stand-ins, nothing real | GitHub Actions secret | the k8s, gitops, security, failover jobs | when the local key changes | every nightly cluster job |
| The agent's release signing key (Ed25519) | Every agent release | offline, never on a server | Nikki, at release | at once only | `docs/runbooks/rolling-out-an-agent-release.md` |
| A host's certificate | One laptop's right to stream | the laptop (Windows' protected store); its fingerprint here | that laptop's agent | revoke at once when lost | below, and HostLifecycleTests |

Images are signed keylessly (cosign with GitHub's OIDC, ADR 0048): there is no signing key to rotate.

## The rotation, in general

1. Make the new value (`openssl rand -hex 24` for a password; the provider's console for a provider's key).
2. `sops edit deploy/clusters/<env>/secrets/<namespace>/<file>.yaml`, change the value, and commit and push it to main;
   Flux applies it within its interval (`flux reconcile kustomization secrets -n flux-system` to hurry it).
3. Restart what reads it (`kubectl -n idleo rollout restart deployment idleo-control-plane-primary`, and the scanner for
   its token); readiness must come back UP on every pod.
4. Check the old value no longer works, then revoke it at the provider where there is one.
5. Note it in the operations log: what, when, and why.

## Tested: the database password

What `scripts/k8s/rotation-test.sh` does every night on the k8s job's cluster, as the steps above:

1. A new password into `idleo-database-application`. The Secret carries the label `cnpg.io/reload: "true"` (without it
   CloudNativePG doesn't watch it, and the role keeps its old password until its next resync, hours later: the drill
   found that), so CloudNativePG changes `idleo_app`'s password to match within seconds (`kubectl -n idleo get cluster idleo-database -o jsonpath='{.status.managedRolesStatus}'`).
2. The new password signs in over TLS; the old one is refused.
3. The control plane restarts, its readiness is UP, and it answers.

The migration user's password is the same with `idleo-database-migration`; the migration Job reads it at the next
release.

## Tested: Razorpay's test keys

1. In Razorpay's dashboard, test mode: Settings, API keys, **Regenerate test key**. The old key stops working at once,
   so do steps 2 and 3 straight after.
2. `RAZORPAY_KEY_ID` and `RAZORPAY_KEY_SECRET` to the new pair, in the SOPS file.
3. For the webhook secret: set the new one in Razorpay's webhook settings and as `RAZORPAY_WEBHOOK_SECRET`, with the old
   one as `RAZORPAY_PREVIOUS_WEBHOOK_SECRET` and `RAZORPAY_PREVIOUS_WEBHOOK_SECRET_UNTIL` an hour ahead, so a webhook
   signed with the old one while Razorpay changes over still lands (TopUpTests
   `thePreviousWebhookSecretWorksOnlyUntilItsGracePeriodEnds`); remove the previous one after that hour.
4. Restart the control plane; make a test top-up on staging and see it credited.

RazorpayX's keys go the same way (`RAZORPAYX_KEY_ID`, `RAZORPAYX_KEY_SECRET`, its webhook secret and the previous one).

## Tested: revoking a laptop's certificate

A laptop lost or stolen, or one host's certificate on two machines:

1. Console, Hosts, the machine, **Remove**, with the reason (or the owner removes it from the host site). Its
   certificates and enrolment code are revoked, its agent's stream is closed, and it's dropped from its owner's lists
   (HostLifecycleTests `removingAnIdleHostRevokesItsCertificatesClosesItsStreamAndDropsItFromTheList`).
2. Its old certificate is refused at the next connection (AgentGatewayTests `aRevokedCertificateIsRefused`): a
   session running on it ends with its lease, at most 2 minutes later.
3. If the owner still has the machine, they add it again and enrol with a new code; it gets a new certificate.

Both tests run on every push.

## The keys that seal stored data

`IDENTITY_INVITECODEKEY`, `PAYOUTS_PAN_KEY`, `IMAGES_REGISTRYTOKEN_KEY`, `MESSAGING_SEALKEY`, `SESSIONS_SECRETS_SEALKEY` and the payer UPI pepper each seal or hash data
already stored: changing one alone makes that data unreadable. Rotate one only when it has leaked, and only with its
re-sealing step (each module's runbook); `IDENTITY_ADMIN_TOTPKEY` sealing admins' second factors means every admin
enrolls again.

`SESSIONS_SECRETS_SEALKEY` seals renters' secrets for their jobs (ADR 0088). Until it's set, nobody can save a secret and the
page says so; nothing else changes. `scripts/go-online/secrets.sh` makes it the next time it runs. If it leaks: delete every row of
`sessions.secrets` (the renters save theirs again), change the key, and tell the people whose secrets they were to revoke them.
