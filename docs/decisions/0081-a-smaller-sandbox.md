# 0081. A job reaches less of the kernel, and leaves nothing on the GPU

- **Status:** Accepted
- **Date:** 2026-12-21

## Context

The sandbox (ADR 0035) was a container with the usual hardening: not root, read-only, no capabilities, its own networks. Three gaps were left.

- **One shared kernel.** Every WSL distribution on a laptop runs on one Linux kernel. A hole in it, reached from a job, is the way out, and what's on the other side is the host's other distributions (Ubuntu, Docker Desktop), which often mount C:. A job had the container runtime's default seccomp profile, which allows hundreds of calls no job of ours makes, and could make user namespaces.
- **The GPU is shared.** Nothing cleared its memory between two sessions.
- **The kernel's age was nobody's business.** In 2026 three holes let an ordinary user become root on Linux 6.18, and one of them has a public way out of a default container.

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

## What was proved, and what only a laptop can

- **On the development distribution** (the same image, on a Mac): every denial, one hostile test each; the profile and the setting put right after being changed; and real work under the profile: the job image's fine-tune, "Run your code", a checkpoint resumed, `pip install` of a wheel, a download from Hugging Face, and PyTorch's data loaders with worker processes.
- **Only on a laptop with a GPU:** what NVIDIA's toolkit describes there, CUDA under this profile, the scrub, and whether GPU memory really is clear afterwards (hostile test 23). Until laptop day these are built and unproved.

## Alternatives considered

- **gVisor, Kata or Firecracker around a GPU job.** A second kernel would be the real answer to the first gap. None can pass WSL's `/dev/dxg` through, so nothing was built:
  - [gVisor](https://gvisor.dev/docs/user_guide/gpu/) supports only NVIDIA's native Linux devices (`/dev/nvidiactl`, `/dev/nvidia-uvm`, `/dev/nvidia#`), and only listed driver versions.
  - [Kata](https://github.com/kata-containers/kata-containers/blob/main/docs/use-cases/NVIDIA-GPU-passthrough-and-Kata.md) hands a whole PCI GPU to its virtual machine through VFIO, with the IOMMU on. In WSL the GPU is Windows' own, and there's no PCI device to hand over.
  - [Firecracker](https://github.com/firecracker-microvm/firecracker/blob/main/FAQ.md) emulates a handful of devices and passes none through.
- **Keeping the default profile and only adding denials.** A call added to a later kernel would be allowed until someone noticed. A list of what's allowed refuses it.
- **Refusing a laptop with other distributions.** It would lose most developers, and their kernel is ours to check either way.
- **Requiring 6.18.68.2.** No stable WSL has it, so no laptop could host.
- **Trusting the driver to clear memory.** It may well do it. Nothing we have read promises it for CUDA on WSL, so we clear it ourselves and test that it's clear.

## Consequences

- A host on an old WSL can't host until they update. It's one button, and the update is Microsoft's.
- A renter's program that needs a refused call fails with "operation not permitted". Debuggers (`gdb`, `strace`), profilers that use `perf`, and databases that insist on `io_uring` are the likely ones. docs/site/writing-a-job.md names them.
- The kernel list needs reading when WSL has a security release. When a stable WSL carries 6.18.68.2, that entry becomes required.
- Switching between GPU sessions takes as long as the scrub, some seconds on a large card.
