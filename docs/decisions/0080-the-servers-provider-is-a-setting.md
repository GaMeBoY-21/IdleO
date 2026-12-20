# 0080. The server's provider is a setting, and the pilot starts at AWS on its free credit

- **Status:** Accepted
- **Date:** 2026-12-20

## Context

Production is one server in Bangalore at DigitalOcean for $48 a month (ADR 0004, ADR 0069). It hasn't been launched yet. The product owner has a new AWS account with up to $200 of free credit, which pays for a server in Mumbai through the pilot's first months. DigitalOcean is still the cheaper place once the credit is gone, so neither can be a leftover.

A server is nearly all the same wherever it is: the first boot (`infra/cloud-init.yaml.tftpl`, `infra/server/`), k3s, the cluster, the checks, Tailscale, Cloudflare. What differs is the machine, its network, its edge firewall, its account and its emergency console.

Two things were measured or added up for this:

- **Memory:** everything the cluster runs peaks at 5.3 GiB; with 30% to spare, 6.9 GiB (ADR 0047, ADR 0069).
- **CPU:** Kubernetes starts a pod only where the CPU it reserves is free. Production's pods reserve 2.3 CPUs at rest (two control planes 1.0, the database and its standby with their backup sidecars 0.54, Flux 0.35, k3s's own 0.2, the rest 0.2) and 2.8 during a release, when a third control plane runs. The work itself is lighter: 10,000 hosts at rest took 1.6 cores (docs/reference/capacity.md).

## Decision

- **`IDLEO_SERVER_PROVIDER` in `deploy/domain.env`, `aws` or `digitalocean`, says whose server it is.** It sits beside the domain, the other thing about production that everything reads from one place. OpenTofu, the scripts in `scripts/go-online/`, preflight and the privacy notice read it there. It is `aws` now.
- **Both are whole and checked.** `infra/` holds both, and makes only the chosen one's resources. `tofu.sh check` plans each with made-up keys, without asking AWS or DigitalOcean anything, and fails unless the plan makes exactly one server, the right one. CI runs it on every change to `infra/`.
- **It's chosen before launch. After that it's a move:** a new server with the database restored on it (going-online.md, "Moving to the other provider"). `launch.sh` refuses when OpenTofu's state holds the other provider's server.
- **At AWS, a `c6a.xlarge` in ap-south-1:** 4 vCPU and 8 GiB at $0.0935 an hour, $68.26 a month. It's the cheapest x86 type in Mumbai with both the memory and the CPU, and has no CPU credits to run out of. With a 100 GB gp3 disk ($9.12) and the public address ($3.65) it comes to **$81.03 a month before tax** (prices from AWS's own price lists, read 2026-12-20). $200 lasts about two and a half months.
- **The disk is 100 GB,** for a year: three copies of the launch year's 7 GB database (primary, standby and the one a restore rehearsal makes) and their WAL, about 24 GB; Ubuntu and k3s 5; the images 10; 180 days of logs 15, which isn't measured yet (server-logs.md). That's 54 GB, and leaves 26 for old releases' images before `DiskFilling` pages at 80%. gp3 grows while the server runs, so too small is easily put right and too big isn't.
- **The same door policy, in AWS's terms:** a security group with the firewall's rules and nothing else; a fixed address (Elastic IP) that is on the network interface before the server boots; IPv4 only; the metadata address only with a token and one hop away (IMDSv2); no IAM role on the server, so no keys to steal from it; termination protection beside OpenTofu's `prevent_destroy`. Canonical's AWS image also carries Session Manager's agent and EC2 Instance Connect, which the first boot takes away. `idleo.nft` and `check-server.sh` are unchanged.
- **OpenTofu's IAM user may make and change the server in Mumbai, and delete nothing** (`infra/aws-policy.json`). Preflight asks AWS whether each action would be allowed (a dry run), refuses the root user's keys, and checks the account's plan and its CPU quota.
- **The emergency way in is the EC2 Serial Console.** It works with the server's whole network broken, opens no port, and needs no IAM role and no agent. It stays off for the account until someone needs it. It asks for a password, so `launch.sh` gives root a random one, kept in `made.env`, which SSH never accepts.
- **The credit is watched at full price.** A budget counts credit as money off by default, so it would stay silent until the first bill. Ours leaves credit out and adds up from December 2026, emailing at $50, $100, $150 and $180: early enough even if only the first $100 was earned. A second one counts what's left after credit and emails when a month costs more than $1.

## Alternatives considered

- **`m7i-flex.large`** (2 vCPU, 8 GiB, $73.55 a month), the type first expected, and the cheaper `m6a.large` ($40.55). Their memory fits and the work would too, but the pods' reservations don't: 2.3 CPUs at rest on 2. Some would never start, and no release could. Lowering the reservations would change the cluster for both providers, to save $28 of credit a month.
- **`t3a.xlarge`** (4 vCPU, 16 GiB, $71.98). Dearer, and it runs on CPU credits.
- **An ARM type** (`c6g.xlarge`, $62.20). Our images are built for x86 only.
- **Session Manager for emergencies.** It needs an IAM role on the server, so its keys could be read from the metadata address, and an agent with a working network: what an emergency may not have.
- **DigitalOcean only,** as ADR 0069 had it. Simpler, but it has no credit, and the pilot earns nothing.
- **Azure for Students.** $100, a cap of 4 vCPUs and, for such accounts, regions outside India; the logs must stay in India (server-logs.md).
- **A setting per script,** or OpenTofu workspaces. Two places to disagree about where production is.

## Consequences

- The pilot's server is free for about ten weeks. Then it costs $81 a month at AWS or a move to $48 at DigitalOcean, about two hours with the service down. The $150 email is the time to decide.
- AWS's ordinary sign-up now puts an Indian account in Sydney, so the account must be made with its "advanced" sign-up (going-online.md).
- The privacy notice names the chosen company and city, so a move changes a legal text. LEGAL(confirm)
- Data out costs money at AWS after 100 GB a month. Files go through R2 and the sites through Pages, so the server sends only the API's and the agents' traffic.
- An IAM user that can't delete can't tidy up either: what's left after a move is deleted by hand in the console.
- What only a real AWS account can prove: that the policy is enough for OpenTofu's real calls, that both budgets are accepted and fire, the first boot on Canonical's AWS image, `check-server.sh` there, and the serial console.
