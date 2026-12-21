# 0081. A job reaches less of the kernel and of the internet, leaves nothing on the GPU, and known miners stop by their build

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

The sandbox (ADR 0035) was a container with the usual hardening: not root, read-only, no capabilities, its own networks. Five gaps were left.

- **One shared kernel.** Every WSL distribution on a laptop runs on one Linux kernel. A hole in it, reached from a job, is the way out, and what's on the other side is the host's other distributions (Ubuntu, Docker Desktop), which often mount C:. A job had the container runtime's default seccomp profile, which allows hundreds of calls no job of ours makes, and could make user namespaces.
- **The GPU is shared.** Nothing cleared its memory between two sessions.
- **The kernel's age was nobody's business.** In 2026 three holes let an ordinary user become root on Linux 6.18, and one of them has a public way out of a default container.
- **The whole web.** A job could open TCP 80 and 443 to any public address, from the host's home connection. Fair use (ADR 0038) caps how much, and the abuse watch looks at what; neither stops a job sending anything anywhere.
- **Known miners only by name.** The blocklist (ADR 0038) could stop a session on an executable's SHA-256, but listed none, so a known miner under its own name was only flagged, and renamed it wasn't even that.

## Decision

### The kernel a job can reach

- **Our own seccomp profile, `agent/distro/seccomp.json`.** It starts from containerd's default and lists what a job may call; everything else is refused with "not permitted". It's built into the runner, written to a memory-backed file, and checked by content before every container, as the network rules are: written again once if it differs, and no job if it still does (`sandbox_not_ready`).
  - **Refused, beyond the default:** `io_uring`; `bpf`, `perf_event_open` and `userfaultfd`; the key rings; `unshare`, `setns` and `clone` with a namespace flag; the whole mount family; `ptrace` and reading or writing another process's memory; file handles; `kexec` and kernel modules; `acct`, swap, `reboot`, `syslog` and their like; `vm86` and `modify_ldt`; `fanotify` and NUMA placement; a program for another processor (32-bit); sockets other than Unix, TCP, UDP and the kernel's own address list; and `personality` beyond the default's values.
  - **`clone3` answers "no such call",** because glibc tries it first and only then falls back to `clone`.
  - **`setsockopt(TCP_ULP)` is refused,** which is what turns on kernel TLS (Dirty Wrap, below).
  - Nothing had to be allowed back. What was run to find out is under "What was proved".
- **No user namespaces in the distribution** (`user.max_user_namespaces=0`, `agent/distro/60-idleo.conf`), checked before every job and set again if changed. Nothing of ours makes one: containerd and the runner are root, and a job is an ordinary user in the first namespace.
  - **The price is the host's.** WSL's distributions share this setting. While IdleO's runs, rootless Podman, and browsers or sandboxes that use user namespaces, don't work in the host's other Linux apps. Docker Desktop's ordinary containers don't need them (its Enhanced Container Isolation does). The job runner's runbook says so.
- **A minimum WSL kernel, 6.18.54.1.** `agent/distro/wsl-kernel.json` lists each fix with its sources and says which are required. An older kernel fails the self-test's `kernel_current` (the host gets no jobs), and setup offers Windows Update and `wsl --update`. `MIN_WSL_VERSION` moves to 2.7.8, Microsoft's fix of CVE-2026-57968 (a Windows user taking over WSL2). In practice the kernel decides: 6.18.54.1 first came in WSL 3.0.3.

| Hole | Fixed in Microsoft's kernel | Required |
| --- | --- | --- |
| [CVE-2026-31431](https://www.cve.org/CVERecord?id=CVE-2026-31431), Copy Fail: root through the kernel's crypto sockets | [6.18.26.1](https://github.com/microsoft/WSL2-Linux-Kernel/releases/tag/linux-msft-wsl-6.18.26.1) (WSL 2.7.8) | Yes |
| [CVE-2026-80521](https://www.cve.org/CVERecord?id=CVE-2026-80521): a use after free in Unix sockets, with a public way out of a default container | [6.18.54.1](https://github.com/microsoft/WSL2-Linux-Kernel/releases/tag/linux-msft-wsl-6.18.54.1) (WSL [3.0.3](https://github.com/microsoft/WSL/releases/tag/3.0.3)) | Yes |
| [CVE-2026-145930](https://www.cve.org/CVERecord?id=CVE-2026-145930), Dirty Wrap: root through kernel TLS | [6.18.68.2](https://github.com/microsoft/WSL2-Linux-Kernel/releases/tag/linux-msft-wsl-6.18.68.2) (no stable WSL on 2026-12-20) | Not yet: the profile refuses the one call that reaches it |

- **The host's other Linux apps are said once.** Setup and the self-test (`other_linux_apps`) list them. Hosting goes on, since refusing would exclude every developer with Docker Desktop. Setup says: "IdleO shares Windows' Linux layer with your other Linux apps (names). Keep no personal files inside them, or remove the ones you don't use." The same words are on the window's settings. The agent keeps that it was told and tells again only about a new one. The server learns how many there are, never their names.

### The GPU

- **A job gets `/dev/dxg` and the driver's files, read-only, and nothing else.** nerdctl's `--gpus` gives what NVIDIA's own description of the machine (a CDI specification) says. The runner makes that description itself for each container and cuts it down, so a newer toolkit that describes more gives a job no more. The self-test's `gpu_devices` looks at what a container really got.
- **A scrub between sessions.** A mark on the distribution's disk says a session has had the GPU; it's written before the container is made. Before the next session, `idleo-gpu-scrub` runs in the same sandbox: it takes all the GPU memory the driver will give, in blocks from 512 MiB down to 2 MiB, writes zeros, waits for the GPU to finish and says how many bytes it cleared. Until it succeeds no session starts (`sandbox_not_ready`, with the scrub's words), and the self-test's `gpu_scrub` fails. The time is a line in the next session's log. It happens before minute 0, so nobody is billed.

### The internet a job reaches

- **Allowed by name, enforced by address.** Each session has a list of names. The runner's DNS forwarder, which already answered every lookup a job made, resolves only names on it; anything else is NXDOMAIN, a count in the session's log ("this job looked up a site that isn't on its list"). Every IPv4 address it returns for a listed name goes into the session's entry of one nftables set, `session_web_v4` (`ifname . ipv4_addr`, with timeouts), for the record's TTL, at least 60 seconds and at most an hour, before the job has the answer. TCP 80 and 443 are accepted only to an address in its own session's entries. Private ranges, the gateway and the VM stay blocked by the rules before that one, as they were. An address a job never looked up through us can't be reached, so neither can DNS over HTTPS to a public resolver. A session's entries are cleared at its start and its end; it holds at most 2,048 addresses.
- **The list:**
  - **Package and model sites, the default:** PyPI and its file host, Hugging Face and its file CDNs and storage, GitHub's code, archives and release downloads, PyTorch's and NVIDIA's package hosts, and conda's. It's data, `api/internet-sites.json`, in groups, each name with why and where it was found. Only GitHub publishes its list; the rest were found from what the sites answered on 2026-12-21, so a site moving its downloads elsewhere breaks jobs until the file follows. A template says which groups its own job downloads from (`internet:`), for the booking screen to say what "No internet" costs it; today that's Run your code's `requirements.txt`.
  - **The session's https link inputs' sites,** added by the control plane. A link to a site in a group brings the group, since that's where its download is redirected (a Hugging Face link to its CDN).
  - **Up to 10 names the renter adds** under Advanced, from the CLI (`--allow-site`) or the SDK. A name must be a site under a public suffix (Guava's copy of the public suffix list); a wildcard is `*.` and one level, never over a whole public suffix (`*.co.uk`, `*.github.io`); never an address, `localhost`, `.local` or `.internal`. The control plane refuses anything else with `site-not-allowed`, naming the field.
  - **Or "No internet":** only the inputs' sites.
  - A link input by address is refused at booking: the job could never reach it.
- **How it travels.** The booking keeps the choice (`sessions.internet`, `internet_sites`; nothing for a session from before, which has the default list). The control plane works out the names when it sends a start and always sends them, `SessionSpec.internet` (additive), as the runner's line protocol's `internet` (additive). A runner that's given none (an agent from before the field) uses the default list it holds, never everything. An agent from before the runner had a list ignores the field, and its jobs reach the web as before until its host updates.
- **The host is told only "Internet: limited to package sites" or "none",** per session and on their machine page; never the names a renter added.
- **What it doesn't stop.** A CDN serves many sites from one address, so an allowed name's address may serve others; a renter's own name can point anywhere they like. Both are on record with the session, and fair use and the abuse watch still apply.

### Known miners, by their build

- **The blocklist holds the hashes of the Linux builds** of each miner's and password cracker's latest release: xmrig (its static build and its three Ubuntu builds), ethminer (both CUDA builds), cpuminer, NBMiner, T-Rex, lolMiner, TeamRedMiner, SRBMiner-Multi, nanominer, BzMiner and hashcat, fifteen in all. Each was downloaded from the project's own release page into an empty folder, hashed, and deleted, never run and never committed, and each entry's `source` is that release's address (docs/runbooks/abuse.md). A job runs Linux programs, so only Linux builds are listed: ccminer publishes only Windows builds and Hydra only source, so they stay names.
- **It reaches hosts the signed way** (ADR 0041): `scripts/release/blocklist.sh` signs the file with the release key and publishes it, and every agent takes the newer list within a day, without a new distribution. The next distribution carries the same file.
- Now that the list has hashes, the runner hashes each program a job starts, once per file (it keeps the hash by device and inode, and skips a file over 256 MB). A listed build stops the session, as ADR 0038 says.

## What was proved, and what only a laptop can

- **On the development distribution** (the same image, on a Mac): every denial, one hostile test each; the profile and the setting put right after being changed; and real work under the profile: the job image's fine-tune, "Run your code", a checkpoint resumed, `pip install` of a wheel, a download from Hugging Face, and PyTorch's data loaders with worker processes. The internet list: hostile tests 26 to 29 (an address never looked up, a name not on the list, DNS over HTTPS by name and by address, and "No internet"), with `pip install` and the Hugging Face download working through it. The blocklist: its test (`cargo test -p runner abuse`) reads the file with its fifteen hashes and sources, and the development key signed it and the agent's check verified it; the hostile run's blocklist checks show a listed build stopped under another name and a newer signed list taken while a distribution runs, with test entries.
- **Only on a laptop with a GPU:** what NVIDIA's toolkit describes there, CUDA under this profile, the scrub, and whether GPU memory really is clear afterwards (hostile test 23). Until laptop day these are built and unproved.

## Alternatives considered

- **gVisor, Kata or Firecracker around a GPU job.** A second kernel would be the real answer to the first gap. None can pass WSL's `/dev/dxg` through, so nothing was built:
  - [gVisor](https://gvisor.dev/docs/user_guide/gpu/) supports only NVIDIA's native Linux devices (`/dev/nvidiactl`, `/dev/nvidia-uvm`, `/dev/nvidia#`), and only listed driver versions.
  - [Kata](https://github.com/kata-containers/kata-containers/blob/main/docs/use-cases/NVIDIA-GPU-passthrough-and-Kata.md) hands a whole PCI GPU to its virtual machine through VFIO, with the IOMMU on. In WSL the GPU is Windows' own, and there's no PCI device to hand over.
  - [Firecracker](https://github.com/firecracker-microvm/firecracker/blob/main/FAQ.md) emulates a handful of devices and passes none through.
- **Keeping the default profile and only adding denials.** A call added to a later kernel would be allowed until someone noticed. A list of what's allowed refuses it.
- **Refusing a laptop with other distributions.** It would lose most developers, and their kernel is ours to check either way.
- **Requiring 6.18.68.2.** No stable WSL has it, so no laptop could host.
- **A proxy that reads the TLS name (SNI) instead of DNS.** It would bind each connection to a name, not to an address a CDN shares. It means a second program in every session's path, and still trusts what the job says. The forwarder already sees every lookup, so the list needed only a set beside it. It can come later if a CDN address is abused.
- **Every name a job looks up, logged, and the web left open.** It records abuse without stopping it, and the record would be a renter's browsing.
- **Trusting the driver to clear memory.** It may well do it. Nothing we have read promises it for CUDA on WSL, so we clear it ourselves and test that it's clear.

## Consequences

- A host on an old WSL can't host until they update. It's one button, and the update is Microsoft's.
- A renter's program that needs a refused call fails with "operation not permitted". Debuggers (`gdb`, `strace`), profilers that use `perf`, and databases that insist on `io_uring` are the likely ones. docs/site/writing-a-job.md names them.
- The kernel list needs reading when WSL has a security release. When a stable WSL carries 6.18.68.2, that entry becomes required.
- Switching between GPU sessions takes as long as the scrub, some seconds on a large card.
- A job that downloads from somewhere else needs its renter to add the site. A job that worked before may fail on a name it looks up, and the log says so. Each site on the default list is ours to keep right.
- A hash only catches a build nobody changed, and each new release is a new build: the list is kept up as releases come out, and the name, the pool lookups and the review queue still catch the rest.
