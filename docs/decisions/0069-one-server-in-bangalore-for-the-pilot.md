# 0069. One server in Bangalore for the pilot, put online by one command

- **Status:** Accepted
- **Date:** 2026-12-11
- **Since:** whose server it is, is one setting, and the pilot runs at AWS in Mumbai on its free credit first ([ADR 0080](0080-the-servers-provider-is-a-setting.md)).

## Context

Everything to run production existed except a place to run it: the chart and GitOps (ADRs 0045, 0046), the cluster's security (ADR 0048), the database with its standby and backups (ADR 0047), the four sites (ADR 0058), and the real services (ADR 0067). The product owner is buying the domain and the accounts. Once they exist, going live should mean typing the keys into files and running one command, with nothing left to build or decide. Architecture rule 1 still holds: nothing at home is exposed, so the Mac is never the server, not even through a tunnel.

The pilot is small: invited hosts and renters in India. The measured peak of everything the cluster runs is 5.3 GiB (docs/reference/capacity.md).

## Decision

- **One DigitalOcean droplet in Bangalore (BLR1), running k3s, is production for the pilot.** It's the smallest size that holds the measured peak with 30% to spare (6.9 GiB): Basic, 4 vCPU, 8 GB, 160 GB, **$48 a month** (digitalocean.com/pricing/droplets, read 2026-12-10). Staging comes later. The "deploy <sha>" commit keeps pinning both environments, so nothing in the release path changes when staging arrives.
- **OpenTofu writes everything at the providers** (`infra/`): the droplet, its firewall, the DNS, HTTPS, the WAF and rate rules, the Pages projects, the R2 buckets, and a token for each thing that uses a bucket, scoped to that bucket alone. Its state is encrypted (OpenTofu's state encryption) and kept in the gitignored `private/go-online/tofu/`. Its passphrase is in `private/go-online/made.env`, and the product owner copies both to the password manager. OpenTofu runs from its own pinned image, so nothing needs installing. An apply never destroys or replaces the droplet or a bucket, and `launch.sh` refuses any plan that would.
- **The server sets itself up as it first boots,** from cloud-init. k3s's hardened settings (`deploy/k3s/server/`: secrets encrypted at rest, the audit log, Pod Security's default, CIS) are written before k3s is installed, so k3s never runs a moment without them. The node's own nftables table drops any pod's traffic to 169.254.0.0/16, the cloud's metadata address, before k3s starts and whatever a network policy says. **No secret goes into the user data,** which anything on the server can read back for the droplet's whole life.
- **Only 80 and 443, from Cloudflare's addresses, and 9443, from anywhere, are open.** The API is proxied through Cloudflare (WAF, the free plan's one rate rule, HSTS). The agents' gRPC is DNS-only, straight to the server on 9443, because their mutual TLS ends at the control plane (ADR 0010). SSH and the Kubernetes API are closed at DigitalOcean's firewall. An operator reaches them over Tailscale, through SSH to the server and a tunnel to 127.0.0.1:6443 (`scripts/go-online/cluster.sh`). If Tailscale fails, DigitalOcean's Recovery Console still works.
- **The first boot is the one exception.** The server can't join Tailscale until it's given a key, and that key may not go in the user data. So `launch.sh` opens SSH for the few minutes that takes, only to the operator's own address (a /32; OpenTofu refuses a range), hands the key over SSH into memory, and closes SSH again whatever happens.
- **"Always Use HTTPS" stays off.** A redirect rule sends everything to HTTPS except `/.well-known/acme-challenge/`, so Let's Encrypt's HTTP-01 check reaches the API's own certificate. Cloudflare checks that certificate too (Full, strict).
- **The four sites go to Cloudflare Pages by direct upload** from GitHub (`.github/workflows/pages.yml`), built with production's addresses. They're uploaded after Flux has reported production's release up, so a site never asks for an API that isn't out yet. The workflow isn't a push suite, so the deploy gate doesn't wait for it.
- **The domain is written once,** in `deploy/domain.env`. Every address, build, certificate, DNS record and the Windows app's production check reads it from there. A build for another domain contains no `idleo.in` anywhere.
- **The security test runs on production itself.** Before deploying, `check-server.sh` (the API server's flags) and the CIS benchmark (`kube-bench.sh`, which fails on anything not already accepted) check the bare server. Right after the first release is up, and before the sites open, `security-test.sh` attacks it from a pod as on the Mac (ADR 0048). It needs a running release to attack, so it can't come before the deploy.
- **Production runs on free credit, with payments off.** `ProductionSettingsGuard` refuses Razorpay's test keys in production, and that guard stays. Live payments are going-live-payments.md.
- **Our own test machine proves each deploy end to end.** One host, marked by an operator command (`test-machine`) before its agent ever connects, may connect with a simulated GPU. Only one account's jobs are offered to it. The smoke test runs it on a GitHub runner (`smoke.yml`): it books a short job, the job runs, and its output downloads.
- **The Windows app finds production through the signed release feed** (ADR 0034), at `releases.<domain>`. Until we have a code-signing certificate, Windows warns about an unknown publisher. We accept that for invited pilot hosts only, and the host guide says so.
- **`scripts/go-online/launch.sh` does it all, in order:** preflight, the server, the release, the attacks, a timed restore of the first backup, the sites, the alerts, and the smoke test. Each step can run again, a failure stops it and says what to do, and it ends with a checklist of what's left to do by hand. `preflight.sh` lists every account, key and record, checks each with its service without printing it, and says what's missing, in order.

## Alternatives considered

- **A tunnel to the Mac.** It breaks architecture rule 1, and production would depend on a laptop's lid and Wi-Fi.
- **A managed Kubernetes (DOKS).** Its control plane is free, but the nodes cost the same and our k3s hardening, audit log and CIS checks wouldn't apply to it. The Mac's k3d is k3s too, so what was rehearsed is what runs.
- **A 4 GB droplet ($24).** It's below the measured peak. The database's standby and a canary's second control plane wouldn't fit.
- **Terraform.** Its licence (BUSL) isn't open source; OpenTofu reads the same providers and encrypts its own state.
- **Cloudflare proxying the agents' gRPC.** It would end their mutual TLS at Cloudflare, so the control plane could no longer see each agent's certificate.
- **SSH open to the world with keys only.** It works, but it's a door we don't need. Tailscale keeps SSH and the Kubernetes API off the internet at no cost.
- **Putting the Tailscale key in the user data.** It would be readable from the metadata address for as long as the droplet lives.

## Consequences

- One server means one failure domain. Losing the droplet loses the service until a new one is made and the database is restored from R2 (backups.md). The database's standby protects against a pod or disk failure, not against losing the machine.
- Each change to the server's first-boot setup reaches only a new server. A running one is changed by hand, as going-online.md says in "Changing the server".
- Tailscale's addresses are blocked on some networks (the Mac's usual one, 2026-12-10). Launch day needs another network, such as a phone's hotspot. Preflight checks it.
- Rehearsed on the Mac's k3d, on production's own folder with a throwaway age key and local stand-ins for R2 and the signed images: Flux decrypting with SOPS, the release through Flagger's canary, the API through the Gateway, a backup, a restore with the ledger's checks, operator commands and the security test. The rehearsal found two things. Operator commands refused to start on production, which is now fixed. Production also refuses draft legal texts, as it should: the lawyer's texts are an item in preflight.
- Production can go online before its lawyer's texts are final: `launch.sh --closed` makes its database start with every country closed (migration V119, read once), so the guard that refuses draft texts for an open country doesn't stop it, and every step is proven on the real server: Let's Encrypt, Pages, the signature policy, the CIS benchmark, Flux's report on GitHub and a restore. Two admins open India in the console once the texts are in; the console refuses while they're drafts. Launch requires every security check to pass, and refuses a rehearsal's settings.
- What only the real server can prove: OpenTofu against the real accounts, Let's Encrypt through Cloudflare, Pages' handling of the query string in redirects (deployment.md has the fallback), DigitalOcean's network and firewall, Tailscale, the signed amd64 images under Kyverno's signature policy, and the CIS benchmark on the real node.
- Open question: when staging gets its own server, and whether production then moves to two nodes. Decide by the pilot's numbers (capacity.md).
