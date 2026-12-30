# Going online (by the product owner)

## Launch day, in order

Everything on one page; each line's section below says more. About three and a half hours in all, two of them `launch.sh` working by itself.

**1. Have ready** (the day before, on your usual network)

| What | How | About |
| --- | --- | --- |
| Every account and key | Each section below, AWS first; type each into `private/go-online/keys.env` | 2 to 3 hours, and up to two days for AWS's quota and the domain's nameservers |
| The tools a launch runs on this Mac (OpenTofu, its plugins and Kyverno's tester): 340 MB the hotspot then needn't carry | `scripts/go-online/launch.sh --dry-run` | 2 min |
| The Mac on power, Docker Desktop and Tailscale running, and nothing else heavy open | | 2 min |
| A USB drive in (a second for the root key's other copy), your password manager open, the phone's hotspot on | | 5 min |

On launch day nobody else pushes to main, no other session either, from step 2 until `launch.sh` is done.

**2. The three keys made on this Mac,** in this order, then one commit. Each is made once: one that preflight says is ready is left alone.

| | Command | About |
| --- | --- | --- |
| The age key | `scripts/deploy/age-key.sh production`, then put what's in `private/age/production.agekey` in the password manager | 2 min |
| The agents' certificates | `scripts/go-online/certificates.sh` asks for a passphrase: into the password manager first | 3 min |
| The app's release key | `scripts/release/new-release-key.sh /Volumes/<drive>/idleo-release.key` | 2 min |
| Commit and push | `git add .sops.yaml deploy/clusters/production/agents-root.pem agent/release-keys/release.pub`, `git commit -m "give production its keys' public halves"`, `scripts/check-changed.sh --fast`, `git push` | 5 min |
| Wait for its deploy | GitHub builds main again and commits "deploy …" (`gh run watch`). Then `git pull` | 20 min |

**3. Is everything there?** On the hotspot: `scripts/go-online/preflight.sh`, until it ends with "ready". Its first TO DO is always the next thing to do. (1 min each time)

**4. Launch:** `caffeinate -dimsu scripts/go-online/launch.sh`, about 2 hours and about 60 MB of the hotspot's data ("Launching", below). If it stops, it says why and gives the line that carries on, `scripts/go-online/launch.sh --from <step>`. Keep the Mac's lid open and on the hotspot until it prints its checklist.

**5. After it,** in this order. Steps marked * are better on your usual network, once `launch.sh` is done: they move gigabytes and don't need Tailscale.

| What | Command | About |
| --- | --- | --- |
| An invite for yourself | `OPERATOR=<handle> scripts/go-online/cluster.sh scripts/k8s/ops.sh create-invites --count 1 --note owner`, then sign in at `https://app.<domain>/`, enter it and choose a username. Only this first one needs a command: once you're an admin, everyone else is **Invite a friend** in the console | 5 min |
| Yourself as the first admin | `OPERATOR=<handle> scripts/go-online/cluster.sh scripts/k8s/ops.sh grant-admin <your address> --reason "runs the pilot" --role owner`, then `https://admin.<domain>/` | 5 min |
| The uptime check | UptimeRobot, three monitors (monitoring.md, "From outside: the uptime check") | 10 min |
| The Windows app * | `IDLEO_RELEASE_KEY=/Volumes/<drive>/idleo-release.key scripts/go-online/release-app.sh --version 0.1.0 --rollout 100`, then `gh workflow run release.yml -f version=0.1.0` | 45 min |
| The blocklist | `IDLEO_RELEASE_KEY=/Volumes/<drive>/idleo-release.key scripts/go-online/blocklist.sh` | 3 min |
| The oldest Windows and drivers a laptop may host on | `IDLEO_RELEASE_KEY=/Volumes/<drive>/idleo-release.key scripts/go-online/host-minimums.sh` (host-minimums.md) | 3 min |
| The jobs renters run | Until this is done the only job on offer is a renter's own image. GitHub builds and pushes the 7 GB job image: `gh workflow run job-image.yml`; its summary prints the image as `name@digest`. Make the package public (`https://github.com/users/GaMeBoY-21/packages/container/idleo-pytorch/settings` **→ Change visibility → Public**; once is enough), or no laptop can download it. Then `scripts/images/publish.sh --catalog <name@digest>` writes `templates/catalog.yaml`, which now offers **Run your code** and **Fine-tune a model**; read the diff, run `scripts/check-changed.sh --fast`, commit and push; it deploys itself. If GitHub can't build it, the Mac can: `docker login ghcr.io -u <you>` (its password is a GitHub classic token with `write:packages`), then `scripts/images/publish.sh --release --registry ghcr.io/gameboy-21/idleo-pytorch`, which uploads the 7 GB itself and writes the catalog | 1 hour, most of it GitHub's |
| The hostile image * | `docker buildx build --platform linux/amd64 --provenance=false -t ghcr.io/<you>/hostile:laptop-day --push agent/runner/tests/hostile`, then make the package public (docs/windows-laptop-test.md) | 10 min |
| The first host | In the console: Invites, **Invite a friend**, and send them the message (invites.md); docs/windows-laptop-test.md is that day | 3 min |
| Messages between renters and hosts, which start paused | In the console, **Flags →** `messages` **→ Run again**, with a reason (at once while you're the only admin), once you're content with the privacy notice and the terms (message-reports.md). Everything else works without them | 1 min |
| Put the keys away | "By hand, once it's up", steps 6, 10 and 11 | 10 min |

## How it works

How production goes online, start to finish (ADR 0069): one server in India running k3s, at AWS in Mumbai or DigitalOcean in Bangalore as one setting says (ADR 0080), the four sites on Cloudflare Pages, and the files in R2. You do the parts that need an account, a key or a payment. You type each key yourself into the gitignored files named below. One command does the rest:

```sh
scripts/go-online/preflight.sh     # what's still missing, in order; run it as often as you like
scripts/go-online/launch.sh        # once preflight says ready: about two hours
```

**Nothing from this runbook is ever committed** except the public files it names (`.sops.yaml`, `deploy/clusters/production/agents-root.pem`, `agent/release-keys/release.pub` and, once the job image is published, `templates/catalog.yaml`). Keys go in `private/go-online/` (gitignored), and then in your password manager. Nobody ever asks you for a key in chat.

**The pilot (ADR 0070)** is the first one or two months: invited friends, on free credit, with no money in or out. So production doesn't need Razorpay, RazorpayX, phone sign-in or a code-signing certificate yet, and preflight doesn't ask for them. `IDLEO_PILOT=true` in `deploy/clusters/production/server.env` makes its database start with top-ups and payouts paused, which can't run again until their provider's keys are set, and builds the sites without phone sign-in. Sign-up is invite-only, as production always is. The console says what's off beside India ("Free credit only · payouts off"); renters' Credit page and hosts' Earnings say it in their own words. going-live-payments.md is what ends it.

**What it costs:** the server, plus the domain. Prices are before tax.

| | AWS, Mumbai (read 2026-12-20) | DigitalOcean, Bangalore (read 2026-12-10) |
| --- | --- | --- |
| The server | $68.26: `c6a.xlarge`, 4 vCPU, 8 GiB, $0.0935 an hour (aws.amazon.com/ec2/pricing/on-demand) | $48: Basic, 4 vCPU, 8 GB (digitalocean.com/pricing/droplets) |
| Its disk | $9.12: gp3, 100 GB at $0.0912 (aws.amazon.com/ebs/pricing) | 160 GB, included |
| Its public address | $3.65: $0.005 an hour (aws.amazon.com/vpc/pricing) | Included |
| Data out | The first 100 GB a month free, then $0.1093 a GB (aws.amazon.com/ec2/pricing/on-demand, "Data Transfer") | Included, up to the droplet's allowance |
| **A month** | **About $81**, paid from the free credit while it lasts: $200 is about two and a half months | **$48** |

Everything else runs on free plans: Cloudflare (DNS, Pages, the WAF, R2 up to 10 GB), Tailscale, Firebase (up to 50,000 monthly users), Resend (100 emails a day), Grafana Cloud and UptimeRobot.

**The order of the accounts,** which preflight asks for them in too:

1. The server's account: AWS's, or DigitalOcean's. A new account's quota can take AWS a day, so it's first.
2. The domain, and Cloudflare's keys.
3. Tailscale's key.
4. Firebase's authorised domains and the service account's key.
5. Resend's domain and key.
6. Grafana Cloud's tokens and where alerts go.
7. GitHub's token.
8. The grievance officer.
9. The legal texts.
10. Production's own keys, made on this Mac.
11. `launch.sh`.
12. What's left by hand.

Each section below is one of preflight's lines: when preflight says TO DO, it names the section.

**The domain is one setting.** It's `IDLEO_DOMAIN` in `deploy/domain.env`, and every address, build, certificate and DNS record reads it from there. If you buy another name than the one written there, change that line, commit it and push it before anything else.

## This Mac

- **The tools:** `brew install kubectl helm sops age jq gh openssl@3`, and Docker Desktop, running. OpenTofu runs from its own image, so there's nothing to install for it.
- **GitHub's command line**, signed in as you: `gh auth login`.
- **Tailscale**, from tailscale.com/download, open and signed in (the next sections make the account).
- **This checkout** on `main`, with nothing uncommitted, and the same as GitHub's: `git checkout main && git pull`.
- **A network that lets everything through.** Preflight's first lines try every service a launch asks (AWS, Cloudflare, Tailscale, Google, Resend, Grafana Cloud, GitHub and Let's Encrypt), and name each one this network blocks or slows. The Mac's usual network resets every connection to Tailscale's addresses (found 2026-12-10) and has been too slow to reach AWS (2026-12-22). If it names one, use another network, such as your phone's hotspot, for Tailscale's setup and for all of launch day.

## The server's account

Whose server production runs on is one setting: `IDLEO_SERVER_PROVIDER` in `deploy/domain.env`, `aws` (Mumbai; what it says now) or `digitalocean` (Bangalore) (ADR 0080). Do only the chosen one's part below; preflight asks for nothing of the other's. Choose before the first launch: afterwards it's a move ("Moving to the other provider", below).

### AWS

1. **Make the account with the advanced sign-up.** AWS has two since September 2026, and its ordinary one (signing in with Google or an email) puts an account with an Indian address in Sydney, with no choice of region. Our logs have to stay in India. On the sign-up page, choose **Sign up for AWS (advanced)** (docs.aws.amazon.com/accounts/latest/reference/getting-started.html links to it), with a root email address, an Indian address and a card (AWS India takes ₹2 and gives it back). When it asks for a plan, choose **Paid**. A new customer's credit is the same on either plan, and is spent first.
   - **If the account is already there,** look at the region menu at the top right of the console. If it offers **Asia Pacific (Mumbai)**, it's an ordinary account: carry on. If not, it's the new kind: at settings.aws.com, **Billing → Upgrade**, then **Projects →** activate **advanced features**, which opens every region. That can't be undone, and no more credit can be earned afterwards, so do step 3 first.
2. **The Paid plan.** The Free plan only starts small servers, 2 vCPUs at most, and IdleO's needs 4; and on it AWS closes the account, with the server in it, when the credit is used or after six months. At console.aws.amazon.com, signed in as root, the **Cost and usage** box on the home page shows the plan: if it says Free, press **Upgrade plan**, then confirm. The credit is still spent first. Preflight checks it too, and says so if AWS won't tell it. **Set no spend limit** (settings.aws.com offers one): at the limit AWS stops the server until the next month.
3. **The credit.** $100 comes with the account. Up to $100 more is earned at $20 each in the console home's **Explore AWS** box (filter: Earn AWS credits): launching and terminating an EC2 instance, setting up a budget, a Lambda function, a Bedrock prompt, and a database or an Amplify app. Terminate and delete whatever they made. "AWS's credit", below, says how long it lasts.
4. **The root user:** sign in as root once, then **your name (top right) → Security credentials → Multi-factor authentication → Assign MFA device**. If there's anything under **Access keys**, delete it: the root user's keys are never used, and preflight refuses them.
5. **The region:** in the menu at the top right, **Asia Pacific (Mumbai) ap-south-1**, before anything below.
6. **The policy:** **IAM → Policies → Create policy → JSON**. Replace what's there with the whole of `infra/aws-policy.json`, **Next**, name it `idleo-opentofu`, **Create policy**. It can make and change the server in Mumbai, and delete nothing.
7. **The user:** **IAM → Users → Create user**, named `idleo-opentofu` exactly. Leave console access off. **Next → Attach policies directly →** tick `idleo-opentofu` **→ Next → Create user**.
8. **Its key:** open the user **→ Security credentials → Access keys → Create access key → Application running outside AWS**. Copy the two values into `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY` in the keys file. The secret is shown once. If the keys file was made before these lines existed, add them.
9. **The quota:** a new account may be allowed fewer CPUs than the server's 4. Preflight says so. If it does: **Service Quotas → AWS services → Amazon Elastic Compute Cloud (Amazon EC2) → Running On-Demand Standard (A, C, D, H, I, M, R, T, Z) instances → Request increase at account level**, value 4 or more, with the region still Mumbai. AWS answers by email, usually within a day or two.

The budgets that watch the credit aren't yours to make: `launch.sh` makes them, and they email `ALERTS_TO`. The server gets no password SSH would take and no SSH from the internet. If you ever need to get in with Tailscale down, see "In an emergency" below.

### AWS's credit

The server costs about **$81 a month** (the table above), so $200 lasts **about two and a half months**, and the first $100 about five weeks. The credit also has an end date of its own: AWS's pages say both 6 and 12 months from opening the account, so read it off the page.

- **How much is left:** **Billing and Cost Management → Credits** (or settings.aws.com → **Billing → Credits remaining**): the amount, and the day it expires.
- **What warns you:** two budgets (`infra/aws-budget.tf`, **Billing and Cost Management → Budgets**). `idleo-credit-used` adds up everything since December 2026 at full price, credit left out, and emails at $50, $100, $150 and $180. A budget left at its defaults counts credit as money off, and would see nothing until the first bill. `idleo-charged` is the other way round: credit taken off, so it emails once a month has really cost more than $1. AWS works both out from bills it updates about once a day, so an email can be a day late.
- **When the $150 email comes** (or the $50 one, if only the first $100 was earned), about two to three weeks are left: decide whether to pay AWS or move to DigitalOcean at $48 a month ("Moving to the other provider", below).
- **Nothing stops by itself** when the credit ends: the Paid plan charges the card.

### DigitalOcean

1. **Make the account** at digitalocean.com and add a card. The droplet is billed by the hour, up to $48 a month.
2. **The token:** in the control panel, **API** in the left menu (cloud.digitalocean.com/account/api/tokens) → **Tokens → Generate New Token**. Name it `idleo-opentofu`, choose an expiry (90 days at most is sensible: a new token is a new line in the keys file), and choose **Custom Scopes**:
   - **droplet:** create, read, update, delete. It adds the read scopes it needs, such as regions, sizes, actions, images, snapshots and VPCs: leave them on;
   - **firewall:** create, read, update, delete;
   - **ssh_key:** create, read, update, delete;
   - **project:** create, read, update, delete;
   - **tag:** create, read, delete.

   A token's scopes can't be changed later; make a new one instead. Copy it, which is shown once (`dop_v1_…`), into `DIGITALOCEAN_TOKEN`.

The droplet gets no root password and no SSH from the internet. If you ever need to get in with Tailscale down, see "In an emergency" below.

## Cloudflare's keys

1. **Buy the domain** at any registrar. Cloudflare Registrar sells at cost, and its domains need no nameserver change.
2. **Put it on Cloudflare**, on the Free plan: in the dashboard (dash.cloudflare.com), **Domains → Onboard a domain** (older screens say "Add a domain"). Type the bare name (`idleo.in`), let it scan for records, and choose **Free**. Delete any records it found that point at the registrar's parking page.
3. **Change the nameservers** at the registrar to the two Cloudflare shows, exactly as written. Turn DNSSEC off at the registrar first, if it's on. It can take some hours; Cloudflare emails when the domain is active. Preflight waits for it.
4. **Turn on R2:** in the dashboard, **R2 Object Storage → Overview**, then accept the free plan. It asks for a card even though the free plan costs nothing.
5. **The account id:** on the domain's **Overview** page, in the API box on the right, "Account ID". Copy it into `CLOUDFLARE_ACCOUNT_ID`.
6. **The API token:** **Manage account → Account API tokens → Create token → Create Custom Token**. If you don't see "Account API tokens", your user isn't the account's Super Administrator. Name it `idleo-opentofu` and give it these permissions:

   | Scope | Permission | Level |
   | --- | --- | --- |
   | Account | Cloudflare Pages | Edit |
   | Account | Workers R2 Storage | Edit |
   | Account | Account API Tokens | Edit (OpenTofu makes each bucket's own token with it) |
   | Zone | DNS | Edit |
   | Zone | Zone Settings | Edit |
   | Zone | SSL and Certificates | Edit |
   | Zone | Zone WAF | Edit |
   | Zone | Single Redirect | Edit |
   | Zone | Config Rules | Edit |

   Under **Zone Resources**, choose **Include → Specific zone →** your domain. Leave the IP filter empty and set no expiry, or put a reminder in your calendar for the day it expires. Copy the token, which is shown once, into `CLOUDFLARE_API_TOKEN`.

Preflight checks each permission by asking Cloudflare for what it would need it for.

## The private network

SSH and the Kubernetes API are closed to the internet. You reach them over Tailscale, free for up to 100 devices.

1. **Make the account** at tailscale.com, with the same Google account you use for the rest, and install Tailscale on this Mac (above).
2. **The key the server joins with:** in the admin console, the **Keys** page (login.tailscale.com/admin/settings/keys) → **Generate auth key**. Leave Reusable off and Ephemeral off. Set its expiry to the days until launch, and turn on Pre-approved if it's offered (only shown when device approval is on). Copy it (`tskey-auth-…`) into `TAILSCALE_AUTH_KEY`. It's used once, and only ever sent to the server over SSH.
3. **After launch** (it's on the checklist): in **Machines**, open `idleo-production`'s **⋯** menu, then **Disable key expiry**. Otherwise the server drops off the private network after 180 days, and only the way in under "In an emergency" reaches it.

## Sign-in

Sign-in is your Google Cloud project's Identity Platform (Firebase), as for the local stack (identity-provider-setup.md).

1. **The web app's three settings:** the same project's API key, auth domain and project id as in identity-provider-setup.md, section 7. They go in `FIREBASE_API_KEY`, `FIREBASE_AUTH_DOMAIN` and `FIREBASE_PROJECT_ID`.
2. **The authorised domains:** Firebase console → **Authentication → Settings → Authorized domains → Add domain**. Add the domain, `app.<domain>`, `host.<domain>` and `admin.<domain>`, and keep `localhost`.
3. **Email sign-in** on (preflight checks it, and Google's below): **Authentication → Sign-in method → Email/Password**, with both **Email/Password** and **Email link (passwordless sign-in)** turned on. Then **Authentication → Settings → Password policy**: **Require enforcement**, minimum length **10**, no character rules.
4. **Google sign-in for everyone:** **Authentication → Sign-in method → Google** turned on, and on the OAuth consent screen (Google Auth Platform → **Audience**), press **Publish app**, so it's "In production". While it's in Testing, only the test users you listed can sign in with Google. With only the basic scopes we use (email, profile, openid), Google doesn't review it.
5. **The service account's key:** make one as identity-provider-setup.md section 12 says (`idleo-erasure`, the role Identity Toolkit Admin and nothing else). Save the downloaded JSON file as `private/go-online/firebase-admin.json` and delete the download. Production uses it to erase accounts and to make the sign-in codes it emails, and the smoke test uses it to sign in its two test people by email link, without a mailbox.
6. **Phone sign-in** isn't in the pilot: its sites are built without it (`IDLEO_PILOT`). After the pilot, set it up as ADR 0068 says (SMS to India only, reCAPTCHA on Enforce, and a budget alert; each text costs money), then set `IDLEO_PILOT=false` so the next build offers it.

## Email

Resend, as email.md says, on `mail.<domain>`.

1. **Domains → Add domain:** `mail.<domain>`, region nearest India.
2. **Its DNS records** in Cloudflare: **DNS → Records → Add record**, each exactly as Resend shows it, **DNS only** (the grey cloud). Don't add a DMARC record: OpenTofu makes `_dmarc.<domain>` itself, and a second one would stop it. Then press **Verify** on Resend's page.
3. **API Keys → Create API key:** Sending access, domain `mail.<domain>` only. Copy it (`re_…`) into `RESEND_API_KEY`.
4. **Webhooks → Add endpoint:** `https://api.<domain>/v1/email-events/resend`, events `email.bounced` and `email.complained`. It's fine that the address doesn't answer yet. Copy its signing secret (`whsec_…`) into `RESEND_WEBHOOK_SECRET`.

DigitalOcean blocks the usual mail ports (25, 465 and 587) and AWS blocks 25, so production sends on Resend's port 2587 at either (`deploy/clusters/production/idleo/values.yaml`). Preflight logs in there with the key.

## Alerts

Grafana Cloud, as monitoring.md, "In production", says, in a stack in the region nearest India.

| Key | Where it comes from |
| --- | --- |
| `GRAFANA_URL` | The stack's address, `https://<stack>.grafana.net` |
| `GRAFANA_RULES_TOKEN` | In the stack: **Administration → Users and access → Service accounts → Add service account**, named `alert-rules`, role **Admin**; then **Add service account token**, expiring a week after launch day (`glsa_…`). The checklist says to delete it once alerts are on |
| `ALERTS_TO` | The address pages go to (yours) |
| `GRAFANA_OTLP_ENDPOINT` and `GRAFANA_OTLP_AUTHORIZATION` | grafana.com → your stack → **OpenTelemetry → Configure**: the endpoint (ending `/otlp`), and `Basic ` followed by the base64 of `<instance id>:<token>` (monitoring.md, step 2) |
| `GRAFANA_PROMETHEUS_URL`, `_USER` and `_TOKEN` | grafana.com → your stack → **Prometheus → Details**: the remote-write endpoint (ending `/api/prom/push`) and the username (a number). Then make a token there (an access policy token with `metrics:write` alone, `glc_…`) |

Then set up the outside check, UptimeRobot, as monitoring.md, "From outside: the uptime check", says. It can wait until after launch: it's on the checklist.

## GitHub

Flux shows each deploy's outcome beside its commit on GitHub, with a token that can do that and nothing else.

GitHub → **Settings → Developer settings → Personal access tokens → Fine-grained tokens → Generate new token**:
- resource owner: the repository's owner;
- **Only select repositories →** IdleO;
- **Repository permissions → Commit statuses: Read and write**, and nothing else;
- an expiry of a year.

Copy it (`github_pat_…`) into `GITHUB_STATUS_TOKEN`.

## The grievance officer

India's IT Rules and the DPDP Act need a named grievance officer on Contact and in the privacy notice (breach.md). Type the name, email and postal address into `GRIEVANCE_NAME`, `GRIEVANCE_EMAIL` and `GRIEVANCE_POSTAL_ADDRESS`. Production refuses development's placeholders. Who it is, and the address shown, is a legal choice: LEGAL(confirm).

## The legal texts

Production refuses to start while an open country's legal texts are drafts, because people would be agreeing to placeholders. India's set is four pages: the terms, the privacy notice, the host terms and the refund policy, in `docs/site/legal/in/` with their versions in the control plane's settings (docs/site/legal/README.md). For the pilot they're its own short texts, version `pilot-2026-12`: an invite-only free pilot, what we keep and why, how to delete it, earnings paid later, and the grievance officer for questions. Preflight checks they're there and not drafts. A lawyer's replace them, with new versions, before paying or payouts open; everyone is then asked to accept them once. LEGAL(confirm)

A set of texts can also come after launch: `launch.sh --closed` puts production online with every country closed, and preflight then lists the texts as **later** (`preflight.sh --closed`). Once they're in and pushed, open India in the console (**Platform → Countries**, markets.md), which refuses while they're drafts, and run `scripts/go-online/smoke.sh` for a job end to end.

## Production's own keys

Three, made on this Mac, each once:

1. **The age key** SOPS encrypts production's Secrets for: `scripts/deploy/age-key.sh production`. Put the contents of `private/age/production.agekey` in the password manager. Commit `.sops.yaml` and push it. `launch.sh` gives the key to the cluster, and the checklist says when to delete the file (deploying.md, "Secrets").
2. **The agents' certificates:** `scripts/go-online/certificates.sh`. It makes our own root, the intermediate and the certificate `agents.<domain>` shows the agents (ADR 0010), and asks you for the root key's passphrase. Put that passphrase in the password manager. Commit `deploy/clusters/production/agents-root.pem` (public) and push it. Afterwards, copy `private/go-online/ca/root.key` to two USB drives kept in two places, and delete it here (certificate-authority.md). The server's certificate is good for 90 days: `scripts/go-online/certificates.sh renew`, then `scripts/go-online/secrets.sh`, commit and push.
3. **The Windows app's release key:** `scripts/release/new-release-key.sh <a file on a USB drive>`. Commit `agent/release-keys/release.pub` and push it. The private half never leaves the drive.

## Launching

With preflight saying ready, on a network that lets Tailscale through:

```sh
caffeinate -dimsu scripts/go-online/launch.sh            # the pilot: India open from the start, on its pilot texts
caffeinate -dimsu scripts/go-online/launch.sh --closed   # every country closed until two admins open India
```

With `--closed`, production's database starts with every country closed (`IDLEO_MARKETS_START_CLOSED` in `deploy/clusters/production/server.env`, read once, when the database is made), so the drafts don't stop it. Every step below runs just the same; only the smoke test differs, as the table says.

It runs eight steps in order. Each can run again, and anything already done is left as it is. A step that fails stops it and says what to do, and where to carry on from.

| Step | What it does | About |
| --- | --- | --- |
| 1. preflight | Everything above, once more | 1 min |
| 2. server | OpenTofu makes the server at the chosen provider, its firewall, the DNS, HTTPS, WAF and rate rules, the Pages projects and the R2 buckets with their tokens. It shows the plan first, and refuses one that deletes or replaces anything. The server sets itself up as a hardened k3s server. SSH is open to this Mac's address alone until the server joins Tailscale, then closed again. Then it checks the server's settings (`check-server.sh`), runs the CIS benchmark (`kube-bench.sh`), and checks from outside that only 80, 443 and 9443 answer | 15 min |
| 3. deploy | Writes the server's address, whether its countries start closed and the encrypted Secrets (`secrets.sh`), commits them and pushes to main after the fast checks. It gives the cluster its age key and starts Flux, then waits for the pinned release, its canary, Flux's report of it on the commit on GitHub, the API's certificate from Let's Encrypt, and `https://api.<domain>` answering | 30 min |
| 4. security | `security-test.sh`: attacks from a broken-into pod, which must all fail. Every check must pass, the signed-image checks among them, and nothing is excused: a run with a rehearsal's settings (`IDLEO_SERVER_EXEC`, `IDLEO_ONLINE`, `CURL_HOME`) is refused before any step. It kills pods on purpose, so it runs before anyone uses production. The table is kept in `private/go-online/security-test.txt` | 20 min |
| 5. backups | Waits for the database's first backup in R2, restores it beside the live one, timed, checks its money adds up (`verify-ledger.sh`), and removes the copy | 20 min |
| 6. sites | Gives GitHub the Pages token and the sites' public settings, then runs `pages.yml`, which builds and uploads the four sites. It then checks each site, the API and the agents' address over HTTPS | 15 min |
| 7. alerts | Turns production's alerts on in Grafana Cloud (`PRE_LAUNCH=off`) and sends a test alert to `ALERTS_TO` | 1 min |
| 8. smoke | `smoke.sh`: signs in on each site, then runs a short job on a test machine of GitHub's and downloads its output. With `--closed`, it signs in on each site and checks that someone signed in is told India isn't open and can't start; the job waits until India opens | 15 min |

**What it takes of a phone's data: about 60 MB,** nearly all of it this Mac talking to the server. Nothing big comes here: the server fetches its own images, and GitHub builds the sites and the test machine. Measured 2026-12-22 by the rehearsal, on the Mac's cluster, unless marked *, which is an estimate.

| Step | To and from this Mac |
| --- | --- |
| 1. preflight | 1 MB * |
| 2. server | 5 MB *, once the tools are here. The tools are 340 MB: OpenTofu 44, its AWS plugin 157, Cloudflare's 36 and Kyverno's tester 100. The dry run brings them, so run it on your usual network first |
| 3. deploy | 14 MB, most of it watching two releases go out |
| 4. security | 13 MB |
| 5. backups | 5 MB: the copy is restored on the server, never here |
| 6. sites | 2 MB *: GitHub builds and uploads them |
| 7. alerts | 1 MB * |
| 8. smoke | 20 MB *: three sites in a browser that's already on this Mac |

**If the network drops,** the step says so and stops, and nothing is left half done: get back online, then run the line it printed (`--from <step>`). Every step can run again.

`scripts/go-online/launch.sh --dry-run` prints what each step would do, checks infra/ and production's folder, and needs no account. `--from <step>` carries on from a step.

**What launch.sh writes** (all gitignored, in `private/go-online/`): `made.env`, the values it made up (database passwords, sealing keys, OpenTofu's state passphrase); `tofu/`, OpenTofu's state, encrypted; `ssh/`, the key that signs in to the server; and the logs. Copy `made.env` and `tofu/` to the password manager once it's done.

## Rehearsing it

`scripts/go-online/rehearse.sh` runs `launch.sh`'s own steps on the Mac's cluster, with production's own folder, on the commit that's checked out (commit first; it needn't be pushed). Everything it needs is made up, in a copy of the repository of its own under `private/rehearsal/`: the age key, the agents' certificates, the keys file, a domain nobody has. A container stands in for R2, a certificate authority of its own for Let's Encrypt, and a Grafana and a mail catcher for theirs. It reads and writes nothing of production's, and takes it all down at the end. `--keep` leaves it up, `--from N` carries on with one that was kept, `--down` takes one down. It needs about 8 GB of memory for Docker and no other cluster or local stack running.

It ends with a line for each step, and the list of what only the real server and accounts prove. `launch.sh` refuses a rehearsal's settings (`IDLEO_SERVER_EXEC`, `IDLEO_ONLINE`, `CURL_HOME`), so nothing rehearsed is ever taken for the real thing.

## If a step stops

It printed what failed and what to do, and the step to carry on from: `scripts/go-online/launch.sh --from <step>`. By step:

- **Any step, the network dropped:** nothing is lost. Get back on a network, then `--from` the step it names. Steps 1, 6, 7 and 8 do no more than ask again. Step 2 carries on from what OpenTofu has already made. Step 3 pushes only what isn't on GitHub yet, and the cluster goes on with the release by itself meanwhile. Step 4 first puts back what a cut-off run left turned off, and step 5 first removes a half-restored copy.
- **2, OpenTofu refused or stopped partway:** the whole of it is in `private/go-online/tofu/plan.log` or `apply.log`. A refused permission names the token that lacks it (above). Running it again carries on.
- **2, the server didn't finish setting itself up:** `scripts/go-online/cluster.sh ssh` (or, before Tailscale, the way in under "In an emergency"; at AWS, **EC2 → Instances → idleo-production → Actions → Monitor and troubleshoot → Get system log** shows it with no way in at all), then `less /var/log/cloud-init-output.log`.
- **2, it couldn't join Tailscale:** the auth key was used or expired. Make a new one, put it in the keys file, and run step 2 again.
- **2, a port is open that shouldn't be:** look at the server's firewall at AWS (**EC2 → Security Groups → idleo-production → Inbound rules**) or DigitalOcean (**Networking → Firewalls → idleo-production**), and at `infra/firewall.tf`.
- **2, AWS wouldn't start the server:** `apply.log` says why. `VcpuLimitExceeded` is the quota ("The server's account", step 9). `InsufficientInstanceCapacity` means that part of Mumbai has none free just now: run step 2 again in an hour. `UnauthorizedOperation` means the policy isn't `infra/aws-policy.json` as it is.
- **2, it says production's server is at the other provider:** `IDLEO_SERVER_PROVIDER` was changed after the server was made. Put it back, or do the move ("Moving to the other provider").
- **3, the release can't start because a key or a setting was wrong:** put it right in the keys file and run step 3 again. It seals the Secrets again, pushes them, and has the release start afresh on them.
- **3, the release isn't up:** `scripts/go-online/cluster.sh kubectl -n flux-system get kustomizations`, then deploying.md, "A failed canary".
- **3, Flux hasn't reported to GitHub:** `scripts/go-online/cluster.sh kubectl -n flux-system describe alert github` and `… logs deploy/notification-controller`. Usually the token in `GITHUB_STATUS_TOKEN` can't write commit statuses (above).
- **3, no certificate:** `scripts/go-online/cluster.sh kubectl -n idleo describe certificate`. Let's Encrypt reaches `http://api.<domain>/.well-known/acme-challenge/` through Cloudflare, so check the DNS record for `api` is there and proxied.
- **4, an attack got through:** each FAIL names it, and ADR 0048's runbooks say what it means. Don't open production until it passes.
- **5, the money doesn't add up:** backups.md. Don't open production.
- **6, a site doesn't answer:** a new site's certificate can take Cloudflare up to 20 minutes, and step 6 waits that long. Check the custom domains in **Workers & Pages → <project> → Custom domains**. If `/hosting/machine/?id=1` loses its query, follow deployment.md's fallback (Single Redirect rules).
- **7, Grafana refused:** the rules token expired, or isn't an Admin's.
- **8, the smoke test failed:** each FAIL says what. The test machine's own run is `gh run list --workflow smoke.yml`.

## By hand, once it's up

`launch.sh` ends with this list:

1. **The test alert** came to `ALERTS_TO`.
2. **A real page:** stop the control plane for five minutes and see `ControlPlaneSilent` arrive, then resolve (monitoring.md, "Test it"):
   `scripts/go-online/cluster.sh kubectl -n idleo scale deploy/idleo-control-plane-primary --replicas=0`, wait, then `--replicas=2`.
3. **Yourself as the first admin.** Sign-up is by invite, for you too, and only an account that's in can be made an admin:
   `OPERATOR=<handle> scripts/go-online/cluster.sh scripts/k8s/ops.sh create-invites --count 1 --note owner` prints a code. Sign in at `https://app.<domain>/`, enter it and choose a username. Then
   `OPERATOR=<handle> scripts/go-online/cluster.sh scripts/k8s/ops.sh grant-admin <your address> --reason "runs the pilot" --role owner`, and sign in at `https://admin.<domain>/` to set up your authenticator (admin.md).
4. **The uptime check:** UptimeRobot on the API's liveness, the website and the renter app (monitoring.md).
5. **Grafana's dashboards:** import `ops/grafana/dashboards/*.json` (monitoring.md, step 3).
6. **Tailscale's key expiry** off for `idleo-production` (above).
7. **The Windows app's first release** (below).
8. **With `--closed`, India,** once its texts are in and pushed: **Platform → Countries → India → Open**, for renting and for hosting (markets.md). Another admin approves, or it waits a day. Then `scripts/go-online/smoke.sh`, for a job end to end.
9. **A laptop on another network:** invite a host (**Invite a friend** in the console, invites.md), install the app from `https://host.<domain>`, rent it out, and run a job on it from a renter account.
10. **Put away:** `private/age/production.agekey`, `private/go-online/made.env`, `private/go-online/tofu/` and `private/go-online/ca/root.key`, each in the password manager or on the USB drives, then delete the age key and the root key here.
11. **Delete the Grafana rules token** (`alert-rules` → its token → Delete). Make another for the next change to the alerts.

## Checking it works

Any time, from this Mac:

```sh
scripts/go-online/smoke.sh                # all of it: the sites, sign-in on each, and a job on a test machine
scripts/go-online/smoke.sh sites          # only the four sites, the API and the agents' address, over HTTPS
```

It runs from this Mac, because it signs its two test people in with the service account's key, which never goes to GitHub; only its test machine runs on GitHub (`.github/workflows/smoke.yml`). Run it after any change you're unsure of. On the cluster itself: `scripts/go-online/cluster.sh scripts/k8s/status.sh`.

## Reaching the cluster

Over Tailscale only:

```sh
scripts/go-online/cluster.sh kubectl -n idleo get pods                              # any command, with a tunnel to the API
OPERATOR=<handle> scripts/go-online/cluster.sh scripts/k8s/ops.sh <operator command>  # credits, invites, hosts, admins
scripts/go-online/cluster.sh ssh                                                    # a root shell on the server
```

The operator commands' runbooks (granting-credits.md, invites.md, hosts.md, admin.md) work the same way through `cluster.sh`.

## The Windows app

The app finds production through its signed release feed, `https://releases.<domain>` (ADR 0034), which OpenTofu put on the releases bucket. To publish a release:

1. Write what changed, in plain words, in `docs/site/releases/<version>/notes.md`, then commit and push it.
2. With the release key's USB drive in:

   ```sh
   IDLEO_RELEASE_KEY=/Volumes/<drive>/idleo-release.key scripts/go-online/release-app.sh --version 0.1.0 --rollout 100
   ```

3. Commit and push the rest of `docs/site/releases/<version>/`, which the publish just wrote: the signed manifest and every file's SHA-256. The website shows them at `/releases/<version>/` once that push has deployed.
4. ```sh
   gh workflow run release.yml -f version=0.1.0
   ```

`release-app.sh` builds the app with production's addresses and the agents' root baked in, signs it, and uploads it with the releases bucket's own key, which it reads from OpenTofu. A version is published once. The workflow checks the feed against the pushed record, attests the files on GitHub and makes the GitHub release from that record, so the two can't differ (ADR 0094). After raising a rollout (`--manifest-only`), commit the record's new manifest too. Later releases roll out as rolling-out-an-agent-release.md says. The abuse blocklist goes to the same feed: `IDLEO_RELEASE_KEY=/Volumes/<drive>/idleo-release.key scripts/go-online/blocklist.sh` (abuse.md), and so do the oldest Windows and drivers a laptop may host on: `scripts/go-online/host-minimums.sh` (host-minimums.md).

If a published version turns out bad: pause its rollout (console, Fleet), so no more laptops get it. If laptops that have it mustn't run jobs, block it under "Versions of the Windows app" with a reason and the words its hosts will read; another admin approves. Publish a fixed version; laptops that take no jobs get it without waiting for the rollout steps.

### Buying the certificate (before opening hosting)

Without a code-signing certificate Windows says "Windows protected your PC" and names an unknown publisher. Invited pilot hosts may get past that, after checking the file's hash (the download page and the host guide say how); **hosting isn't opened to anyone until the programs are signed**.

What one person in India can buy, from the sellers' own pages on 29 December 2026 (prices before tax and card charges; 1 EUR ≈ ₹100, 1 USD ≈ ₹92.5; no certificate may last more than 460 days):

| Seller | Before a company (an individual) | After (a company) | Price a year | Key | Papers and time | Name Windows shows |
|---|---|---|---|---|---|---|
| [Certum, Standard in the Cloud](https://shop.certum.eu/standard-code-signing-in-the-cloud.html) | yes | yes | from €209, about ₹20,900 | cloud (SimplySign), 5,000 signatures a month, signs from a Mac | ID (an online check or photos) and a utility bill; for a company its registration; [time not stated](https://support.certum.eu/en/code-signing-required-documents/) | the person, or the company |
| [SSL.com IV](https://www.ssl.com/products/software-integrity/code-signing/iv/) / OV | yes (IV) | yes (OV) | $129 and eSigner $180, about ₹28,600; a YubiKey instead is $379 once, about ₹35,000 | cloud (eSigner) or a shipped YubiKey | government ID, 3 to 5 days; for a company its registration | the person, or the company |
| Sectigo OV | no | yes | from $536, about ₹49,600 (on five years) | a shipped token | company papers | the company |
| DigiCert | no | yes | from $696, about ₹64,400 | cloud or token | company papers | the company |
| GlobalSign | no | yes | not printed | a shipped token | company papers | the company |
| [Microsoft Artifact Signing](https://learn.microsoft.com/en-us/azure/artifact-signing/quickstart) | no: individuals only in the US and Canada | no: India isn't listed | | | | |

SignPath's free signing is for open-source projects only, and so is Certum's cheaper "Open Source" certificate. An EV certificate no longer skips SmartScreen's warning ([Microsoft](https://learn.microsoft.com/en-us/windows/apps/package-and-deploy/smartscreen-reputation)), so it isn't worth its price here.

**Buy Certum's Standard Code Signing in the Cloud.** It is the cheapest, it signs from the Mac with nothing to ship through customs, and the same seller takes a company later. Before paying, ask Certum in writing whether they validate an individual living in India: neither seller's page says either way. If not, buy SSL.com IV with eSigner.

Two things to know before buying as an individual: Windows will show your own legal name to every host, and moving to a company later changes the publisher, so SmartScreen's trust starts again.

Then, once, on the Mac that publishes:

```sh
brew install jsign osslsigncode
```

and write `private/release-signing.env` (git-ignored; `publish.sh` reads it). Keep the secret on the USB drive with the release key, never in the repository or a chat:

```sh
IDLEO_SIGN_WITH=cloud
IDLEO_SIGN_SERVICE=CERTUMCLOUD          # ESIGNER for SSL.com, with IDLEO_SIGN_KEYPASS_FILE as well
IDLEO_SIGN_SECRET_FILE=<a file on the drive>   # holds what jsign takes as --storepass (see jsign's page for the service)
IDLEO_SIGN_PUBLISHER="<the name on the certificate, exactly>"
```

With a USB token instead: `IDLEO_SIGN_WITH=token` and `IDLEO_SIGN_PKCS11=<the token maker's PKCS#11 library>`; the PIN is asked at the terminal. Every setting is described in `scripts/release/sign-windows.sh`, and `scripts/release/sign-windows-test.sh` tries the whole of it with a software token and a test certificate.

From then on every program in the app and the setup program are signed and timestamped, and publishing fails if one isn't. Setup's words about Windows' warning go by themselves in a signed build; the page's (`web/src/features/hosting/AddMachine.tsx`) and the guide's (`docs/site/host-guide.md`) are changed in the change that adds the certificate. **The first signed releases still warn** until SmartScreen has seen enough downloads of them: keep the page's words saying so until it stops.

Changing the publisher (a person to a company): installed apps take only programs signed by the publisher of the one running. First publish a release signed with the old certificate and built with `IDLEO_SIGN_NEXT_PUBLISHER="<the new name>"`; once laptops run it, sign with the new one.

## Changing the server

The server is never made again by OpenTofu: what it was told as it first booted reaches only a new server.

- **Its firewall, DNS, Cloudflare's rules, Pages or R2:** change `infra/`, push, then `scripts/go-online/launch.sh --from 2`. It shows the plan and applies it, and refuses anything that deletes or replaces.
- **k3s's settings** (`deploy/k3s/server/`): after pushing, copy the changed file to `/etc/rancher/k3s/` on the server (`scripts/go-online/cluster.sh ssh`), then `systemctl restart k3s`. Then check it: `scripts/go-online/cluster.sh scripts/k8s/kube-bench.sh`.
- **k3s's version:** change it and its checksums in `infra/server/set-up.sh`, push, copy the script to `/usr/local/sbin/idleo-set-up` on the server and run it. It installs that version in place and waits for the node.
- **Ubuntu's own updates** install by themselves (unattended-upgrades). A kernel update needs a reboot: `reboot` from the server's shell, at a quiet hour. The whole service is down for a few minutes, longer than a batch lease (2 minutes), so running jobs stop: turn maintenance mode on first, wait for the running sessions to end, and turn it off once it's back (maintenance-mode.md).
- **A bigger server at AWS:** `aws_instance_type` in `infra/variables.tf`, then `launch.sh --from 2`. It's off for a few minutes, keeps its address and its disk, and can go back to a smaller type the same way. **A bigger disk:** `aws_disk_gb`, then `launch.sh --from 2`. It grows while the server runs; then, on the server, `growpart /dev/nvme0n1 1 && resize2fs /dev/nvme0n1p1` gives Ubuntu the room. It can never shrink.
- **A bigger droplet at DigitalOcean:** `droplet_size` in `infra/variables.tf`, then `launch.sh --from 2`. DigitalOcean resizes it in place, with the server off for a few minutes, and its disk grows too (the provider's `resize_disk`), which can't be undone: there's no going back to a smaller size. At either, the database's volumes are folders on that disk, so they grow with it. Leave `database.storage` as it is: local-path can't resize a claim, and CloudNativePG would stop at the failed resize and make no new standby after a failover (the rehearsal on the Mac found it).

## Moving to the other provider

Changing `IDLEO_SERVER_PROVIDER` on running production doesn't move it: it would make a second, empty server and leave the data on the first. `launch.sh` refuses, as long as the first is in OpenTofu's state. A move is a new server with the database restored on it, about two hours with the service down, so choose a quiet day:

1. **The new provider's account** and its keys in the keys file ("The server's account").
2. **Stop new work:** turn maintenance mode on and wait for the running sessions to end (maintenance-mode.md).
3. **Stop the old server.** First see that the database's newest change is in R2: `scripts/go-online/cluster.sh kubectl -n idleo get cluster,backups` says `Continuous archiving` is working (backups.md), and wait a minute after the last write. Then stop the server at its provider, so nothing more is written there. Don't delete it yet.
4. **Change the setting** in `deploy/domain.env`. The privacy notice then names the other company and city: LEGAL(confirm). In the same commit have production's database start from its backups, in `deploy/clusters/production/idleo/values.yaml` (backups.md, "Reopening on the backups", says what each is): `database.recovery.from: idleo-database`, and `database.backups.name: idleo-database-2`, a name its backups never had. Push.
5. **Let go of the old server** in OpenTofu's state, which deletes nothing. From AWS: `scripts/go-online/tofu.sh state rm $(scripts/go-online/tofu.sh state list | grep '^aws_')`. From DigitalOcean: the same with `'^digitalocean_'`.
6. **A new Tailscale key** (the first was used up), and in Tailscale's **Machines** remove the old `idleo-production`, so the new one gets the name.
7. **The new server:** `scripts/go-online/launch.sh --from 2`. It makes it, points the DNS at it, and starts the release on the restored database. Then the money check: `scripts/go-online/cluster.sh ops/backup/verify-ledger.sh --cluster idleo-database`.
8. **Maintenance mode off,** `scripts/go-online/smoke.sh`, and a look at it for a few days.
9. **Then delete the old one by hand,** or it goes on costing money. At AWS, in this order: EC2 → the instance → **Actions → Instance settings → Change termination protection** off, then **Instance state → Terminate**; **Elastic IPs → Release**; **Network Interfaces → Delete**; **VPC → Your VPCs → Delete**; the two budgets; and the IAM user's access key. At DigitalOcean: the droplet → **Destroy**, its firewall, and the API token.

## In an emergency

If Tailscale is down, or the server is off it, both providers have a console that works whatever the network does and opens no port.

**At AWS: the EC2 Serial Console.** It's off for the whole account until you turn it on.

1. In the console as yourself (the root user, or an administrator; `idleo-opentofu` can't), region Mumbai: **EC2 → Dashboard → Account attributes → EC2 Serial Console → Manage → Allow → Update**.
2. **EC2 → Instances → idleo-production → Connect → EC2 serial console → Connect**, then press Enter.
3. Sign in as `root` with `SERVER_CONSOLE_PASSWORD` from `private/go-online/made.env` (or the password manager). `launch.sh` made it, and it works here only: SSH never takes a password.
4. Afterwards, sign out (`exit`) and turn it off again at the same place. The next `launch.sh --from 2` turns it off too.

**At DigitalOcean: the Recovery Console.** DigitalOcean's control panel → the droplet → **Settings → Recovery Console → Launch Console**. It works whatever the network does. It asks for root's password, which the droplet doesn't have until you press **Reset Root** under the same Settings; DigitalOcean emails one. Change it at once, and once you're back in over Tailscale, lock it again (`passwd -l root`).

**If the server is lost,** make a new one at the same provider and start it on the database's backups in R2. What's lost is what wasn't archived yet, at most about 30 seconds (docs/reference/service-levels.md). A payout or a refund is never sent before it's archived (ADR 0101), so the restored database can't pay one again.

1. At AWS, if the instance is still listed, terminate it (termination protection off first); its address stays and goes to the new one. At DigitalOcean, take the old droplet out of OpenTofu's state: `scripts/go-online/tofu.sh state rm 'digitalocean_droplet.production[0]'`.
2. Have the database start from its backups, in `deploy/clusters/production/idleo/values.yaml`, and push: `database.recovery.from` is the name it backs up under now (`database.backups.name` there, or `idleo-database` if that has never been set), and `database.backups.name` becomes a name no backup has had (`idleo-database-2`, then `-3`).
3. In Tailscale, remove the old `idleo-production` and make a new auth key (step 6 of "Moving to the other provider"), then `scripts/go-online/launch.sh --from 2`.
4. As soon as it's up, erase again whoever was erased since the backup, then run the money check:

   ```sh
   OPERATOR=<handle> scripts/go-online/cluster.sh scripts/k8s/ops.sh reapply-erasures
   ```

   ```sh
   scripts/go-online/cluster.sh ops/backup/verify-ledger.sh --cluster idleo-database
   ```

   If either fails, pause payouts and top-ups in the console and find out why before anything else.
5. Read "What a restore undoes" (backups.md) for what has to be done again by hand, then `scripts/go-online/smoke.sh`.

What comes back by itself, as drilled (service-levels.md): laptops reconnect with their certificates, jobs that were running are treated as their laptop's being lost (ADR 0095: on from a checkpoint, or again only where that does no harm) and are settled, payouts that were being sent go on under the same key, and uploads carry on. Do nothing to them. A job booked in the last seconds before the loss is simply gone: the renter books it again. Leave `database.recovery.from` as it is afterwards: it is read only when the database is made.
