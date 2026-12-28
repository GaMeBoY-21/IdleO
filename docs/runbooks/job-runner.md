# The job runner

What to do when jobs don't run, or run wrong, on a host (ADR 0035). The renter sees one plain sentence for each ending
(`api/endings.json`); this page is for the person who has to find out why.

## Where to look

| What | Where |
| --- | --- |
| The host's self-test, with the runner's checks (`runner`, `scratch_encryption`, `windows_current`, `gpu_driver_current`, `kernel_current`, `gpu_in_container`, `gpu_scrub`, `cuda_matmul`, `network_lockdown`) | Admin console, Hosts, the host; or `scripts/install-report.sh` for a laptop on the local stack |
| The ending a session had | The session's page in the admin console; its code is one of `api/endings.json` |
| The runner's own log, one line for each step of an attempt, with how long each took (`timings`) | In the distribution: `journalctl -u idleo-runner` (a laptop: `wsl -d IdleO-<version> -u root -- journalctl -u idleo-runner`; the local stack: `scripts/dev-distro.sh exec -- journalctl -u idleo-runner`) |
| The sandbox's rules as loaded | `idleo-runner rules` inside the distribution; its table comment carries the hash of `agent/distro/sandbox.nft` |
| The wall round our own services (ADR 0089) | `systemctl show idleo.slice -p IPAddressDeny -p IPAddressAllow` inside the distribution, against `agent/distro/idleo.slice` |
| What's running | `nerdctl --namespace idleo ps` inside the distribution |

## By ending

| Code | Meaning | What to do |
| --- | --- | --- |
| `image_pull_failed` | The job image couldn't be downloaded, or isn't pinned by digest | Is the registry reachable from the laptop? Does the catalog's digest exist there (`scripts/images/publish.sh`)? A digest that isn't in the registry is never committed. |
| `sandbox_not_ready` | The network rules, the seccomp profile or the user-namespace setting aren't as they should be even after being put right, the kernel can't encrypt a scratch disk, or the GPU's memory couldn't be cleared, so no job runs | The session's log says which. Rules: `systemctl status idleo-sandbox` inside the distribution. The wall round our own services ("idleo.slice …"): `systemctl revert idleo.slice`, then restart the runner; if it still says so, the kernel can't filter by cgroup, and the owner updates WSL (`wsl --update`). The others: "Scratch encryption" and "The kernel and the GPU" below. The runner refuses to start a job without any of them, on purpose; never work around it. |
| `abuse_stopped` | The runner stopped the job for running a listed build or looking up a mining pool a second time | An admin's decision, not a fault: docs/runbooks/abuse.md. |
| `invalid_input` | An input or a resume checkpoint couldn't be staged or used | The renter's, and the job's own words say how. If every input of every renter fails, look at storage. |
| `out_of_memory`, `scratch_full`, `timed_out` | A limit the template set was reached | Not a fault; the renter chooses more memory, less disk use or more time. If a template's limits are wrong, change the catalog. |
| `outputs_upload_failed` | The job finished by itself but its outputs couldn't be saved (one that failed or was stopped keeps its own ending, and its log says what was and wasn't saved, ADR 0091) | Storage or the laptop's connection. The renter is not charged for it as a fault of theirs. |
| `runner_failed`, `bad_request`, `unsupported_version` | The runner or the agent broke the protocol | A bug or a half-finished update. The agent and the runner are compatible within a protocol version; `hello` says each one's. Update the laptop. |
| `lease_expired` | The agent stopped renewing: the runner stopped the job on its own clock | The laptop went offline or asleep. Not a fault; the session resumes from its last checkpoint elsewhere. |

## A job that reaches somewhere it shouldn't

Treat it as a security incident. The 29 hostile tests (`agent/runner/tests/hostile/run.sh`) and the self-test's
`network_lockdown` exist to say it can't. If a host's self-test reports `network_lockdown` failed ("a job can reach the
home network"), suspend the host (`suspend-host`, docs/runbooks/hosts.md) and keep its report: it names the addresses that
answered.

## Scratch encryption

Every session's scratch disk is a LUKS2 volume whose key is made for the attempt and lives only in the runner's memory
(ADR 0038). When the session ends the volume is closed and erased; if the runner restarts it adopts running jobs, and a
volume whose key it no longer has is simply unreadable, which is the point.

- **The self-test's `scratch_encryption` failed on a laptop** ("the kernel can't make an encrypted volume"): the runner will
  say `sandbox_not_ready` and the host isn't offered sessions. Check inside the distribution that the kernel has dm-crypt:
  `modprobe dm_crypt` and `grep dm_crypt /proc/modules`. Microsoft's WSL kernel ships it as a module (`CONFIG_DM_CRYPT=m`);
  an old WSL kernel or one the owner replaced with `kernel=` in `.wslconfig` may not. Ask the owner to run `wsl --update`
  and remove a custom `kernel=` line, then run the self-test again. Never make a plain disk to get past it.
- **A development distribution that can't** (a Mac whose Docker VM has no dm-crypt) only says "skipped" and makes plain disks.
- **Nothing of a session should be outside the encrypted disk**, the job's printed lines included (nerdctl's own log file is a
  link onto it). If you find a file of a session's elsewhere in the distribution, that is a leak: keep it, suspend the
  host, and hostile test 15 or the watch test in `agent/runner/tests/hostile/` needs a new case.
- **A host with administrator rights can still read a running job's memory.** Say so if asked; don't promise otherwise.

## The kernel and the GPU

What a job may ask of the laptop's kernel, and what's left on its GPU (ADR 0081).

- **`kernel_current` failed:** WSL's kernel is older than `agent/distro/wsl-kernel.json` allows. The owner opens PowerShell,
  runs `wsl --update`, then `wsl --shutdown`, and runs the self-test again. If it still fails, they have a custom `kernel=`
  line in `%USERPROFILE%\.wslconfig`: they remove it. If `wsl --update` finds nothing, Windows Update has it.
- **`windows_current` or `gpu_driver_current` failed:** Windows or the NVIDIA driver is missing security fixes, so the laptop
  gets no new jobs; its window says which, with a button (docs/runbooks/host-minimums.md).
- **The window says "WSL shares Windows' network"** (the host site: "Fix needed"): the owner turned on WSL's mirrored networking
  after setup, so the laptop gets no new jobs. They take `networkingMode=mirrored` out of `%USERPROFILE%\.wslconfig` and restart;
  until WSL restarts it still runs mirrored, and the window goes on saying so. The agent's log says which of the two it found.
  With no such line, the file couldn't be read and WSL didn't answer: the log says that too.
- **A renter's program says "operation not permitted"** where it works elsewhere: it makes a call the profile refuses
  (`agent/distro/seccomp.json` lists them). Debuggers, `strace`, `perf` and programs that insist on `io_uring` do. Inside the
  distribution, `journalctl -k | grep -i seccomp` doesn't show them, since a refusal isn't logged: run the program under
  `strace` on your own machine to see which call it is. Allow one back only for real work that can't do without it, with why.
- **A host says Podman, or a browser in their Ubuntu, stopped working:** IdleO turns user namespaces off, and WSL's
  distributions share that setting. It comes back when IdleO's distribution isn't running and WSL restarts
  (`wsl --shutdown`). It can't be on while jobs run. Docker Desktop's ordinary containers aren't affected.
- **`gpu_scrub` failed, or sessions end `sandbox_not_ready` with the scrub's words:** the GPU's memory couldn't be cleared, so
  the host takes no session until it is. The usual cause is another program holding the GPU (a game); close it and run the
  self-test. The mark that says a session had the GPU is `/var/lib/idleo/gpu-used`. Never delete it by hand to get past this.
- **`gpu_in_container` failed with "a job is given more than the GPU":** a container got a device or a file that isn't the driver's.
  Suspend the host, keep its report and read `agent/runner/src/gpu.rs`: NVIDIA's toolkit describes something new.

## A job that can't reach a site

A job reaches only the names on its session's list (ADR 0081): the package and model sites of `api/internet-sites.json`
unless its renter chose no internet, its https links' sites, and up to 10 its renter added. A name off the list is
"Name or service not known" to the job, and its log says "this job looked up a site that isn't on its list, and was refused"
with a count. The renter adds the site under Advanced when they book again (docs/site/writing-a-job.md, "What your job can
reach"). If a site on the default list has moved its downloads (a new CDN name, so every `pip install` or Hugging Face
download fails), add the new name to its group in `api/internet-sites.json` with why and where it was seen: the control
plane sends it with the next start, and the runner's own copy, used only for agents that send no list, moves with the next
release. A self-test's `network_lockdown` failing with "the home network is unreachable, but so is the internet" means
none of pypi.org, huggingface.co and github.com opened from a job: the same thing for all three, or the forwarder. If it
says "a job can reach a public address it never looked up", the list isn't enforced: treat it as the section above.

## Fair use of the host's internet

Each session gets two limits, in one table (`inet idleo_fair`) the runner owns (ADR 0038): 50 new connections a second (burst
100) and an upload of at most half of what the agent measured on the laptop's line, never under 5 Mbit/s. They drop packets
over the rate rather than queue them. The runner's own transfers (outputs, checkpoints) are not counted. The owner sees the
upload figure on the machine page. A renter's complaint that "uploads are slow" is this: the cap is real. Before the host
app has checked the line's speed the floor applies.

## Abuse

A listed build or a second mining-pool look-up stops a job (`abuse_stopped`) and suspends its renter; a listed name, a first
look-up, dropped connections or mining-like numbers only flag. All of it, and what to say, is docs/runbooks/abuse.md.
