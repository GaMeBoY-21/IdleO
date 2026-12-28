# 0092. A laptop hosts only on a Windows and an NVIDIA driver with their fixes

- **Status:** Accepted
- **Date:** 2026-12-28
- **Builds on:** [ADR 0081](0081-a-smaller-sandbox.md) (the oldest WSL kernel), [ADR 0041](0041-host-quality.md) (signed lists in the release feed), [ADR 0085](0085-smaller-gpus.md) (which cards host)

## Context

A job is given `/dev/dxg`, which leads straight to Windows' graphics kernel and NVIDIA's driver. A hole there passes the container, WSL and every Windows account at once, so nothing we build inside Linux helps against it: only the vendors' fixes do. In 2026 there were several. CVE-2026-145330 (Microsoft, December 2026) lets kernel access in a guest VM run code on the host through the virtualized graphics path. NVIDIA's September 2026 bulletin (5861) fixes its Windows drivers.

Until now setup asked for Windows 10 22H2 or later and for a driver new enough to run CUDA 12. Neither said anything about fixes, and nothing looked again after setup.

## Decision

- **The minimums are one data file with sources**, `agent/distro/host-minimums.json`, beside the WSL kernel's: for each supported Windows release the least build **with its revision** (the UBR), and for each NVIDIA branch the least version, GeForce and workstation cards apart. Every entry names the vendor's own advisory; a blog is never a source. The newest generally available fix is the minimum.
- **Compared the way the vendors fix things.** Windows by release: 26200.10248 says nothing of 28000.2000. Drivers by branch: a higher number in another branch isn't proof of a fix. A release or branch the file doesn't have can't host, nor can a Windows past the last day it gets security updates, by its edition, nor one whose version can't be read.
- **One rule, three places** (`idleo_release::minimums`): setup asks for the versions before it installs anything; the self-test has two checks, `windows_current` and `gpu_driver_current`; and the running agent looks every day, at once when a newer list arrives, and every minute while the laptop is out of date, so an update is noticed without a restart of the app.
- **Too old means no new job, never a stopped one.** The agent says so in its heartbeat (`out_of_date`), the matcher passes the laptop over, and the agent declines an offer that crossed on the way. The running job finishes. The owner sees one sentence and one button: **Open Windows Update**, or **Get the driver**.
- **Raised without an app release.** The same file, signed with the release key, goes in the release feed (`stable/host-minimums.json`), read, verified and sent to agents on the blocklist's terms (`HostMinimums`, `UpdateHostMinimums`); setup reads it too. A signed list can only raise the app's own copy: each entry is the higher of the two, and an end date the earlier. So a stale or stolen list can cost hosts work, and never lets an older Windows in.
- **An alert when nobody has looked for 45 days** (`HostMinimumsStale`), from the list's own date. docs/runbooks/host-minimums.md says which pages to read.

## Alternatives considered

- **Trust Windows Update to have done it.** An owner can pause it for weeks, and drivers are often years old.
- **Compare only the major version, or take any higher number.** 610.60 is a higher number than 596.86 and lacks fixes that one has.
- **Enforce it on the control plane, from the versions the agent reports.** The matcher would have the rule and the laptop another copy; setup and the window need it on the laptop anyway. One rule, on the laptop, and its answer in the heartbeat. A host who changes the agent can lie about it either way.
- **Stop the running job.** The renter loses their work, and the hole was there when the job started.
- **An optional field in the release manifest.** Raising a minimum would then need a new app release to be signed.

## Consequences

- On the day a minimum is raised, laptops below it stop earning until they update. The runbook says when to wait a week and when not.
- Windows 11 24H2 Home and Pro, whose updates ended on 13 October 2026, can't host. Windows 10 hosts only with Extended Security Updates.
- Neither Microsoft advisory names WSL. Both say guest VM to host, and WSL 2 is a guest VM with the shared GPU, so we count it as affected.
- NVIDIA's bulletin has no row for its R620 branch; the file's entry is the branch's first general release after it, which is an inference and says so. Laptop makers' own builds named only in the bulletin's text (610.60, 596.71, 582.67) aren't accepted: the table asks for more.
- Enterprise hotpatch builds carry December's fix under a lower number and are refused until the laptop's next ordinary update.
- What only a laptop proves: that the registry gives the version Windows Update shows, and that NVML's driver version is the one NVIDIA's app installed (docs/windows-laptop-test.md).
