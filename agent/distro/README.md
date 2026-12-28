# The sealed Linux image

The Windows installer will import this into WSL2 as its own distribution, `idleo`, so that renters' jobs run in a Linux
space that is ours, locked down, and never the Store's or downloaded at install time.
This folder builds it, with tests; `IdleO-Setup.exe` imports it (ADR 0033).

## What is in it, and why

| What | Why |
| --- | --- |
| Ubuntu 24.04, minimal, pinned by digest (`Dockerfile`) | A base we can name exactly and rebuild. |
| systemd | `wsl.conf` turns on WSL's systemd, which starts containerd; the image has nothing else that starts itself. |
| containerd and runc, at pinned versions | The container runtime the runner starts each job with. No Docker Desktop, no Docker daemon. |
| The NVIDIA container toolkit, pinned, from NVIDIA's repository, whose key is checked by fingerprint | Lets a container see the GPU through the Windows driver (`/usr/lib/wsl`). **No NVIDIA driver is installed**: a Linux driver inside WSL breaks GPU access (`phase0/wsl/gpu-common.sh` checks). |
| `wsl.conf` (`agent/distro/wsl.conf`) | The lockdown: no Windows drives mounted, no way to launch Windows programs, no Windows PATH. The same file Phase 0 applies by hand on the Asus. |
| `verify-lockdown.sh` and `gpu-common.sh` in `/usr/local/share/idleo/` | The proof that the lockdown took effect, runnable inside the image on a real laptop. One file, `agent/distro/verify-lockdown.sh`, used here and by Phase 0. |
| The `idleo` system user, no login shell, in no other group | What jobs run as. |
| The GPU-check image, `/opt/idleo/images/gpu-check.tar` (`gpu-check.Dockerfile`), imported into containerd on first boot by `idleo-images.service` (`import-images.sh`) as `docker.io/idleo/gpu-check:local` | The runner's own throwaway containers: the self-test's look at what a GPU container is given and at the network, and `idleo-gpu-scrub` (`gpu-scrub/scrub.c`), which writes zeros over the GPU's memory between sessions (ADR 0081). |
| `60-idleo.conf`, a sysctl file | Nobody in the distribution can make a user namespace (ADR 0081). |
| The seccomp profile (`seccomp.json`) and the oldest WSL kernel allowed (`wsl-kernel.json`) | Not files in the image: both are built into the programs that read them, the runner and the agent. |
| nerdctl and the three CNI plugins a session network needs (bridge, host-local, loopback), each download checked against a SHA-256 in the `Dockerfile`; nftables | What the runner starts containers with, and the firewall that keeps a job off the home network. No Docker. |
| `/usr/local/bin/idleo-runner`, built from `agent/runner/`, with `idleo-sandbox.service` (loads `sandbox.nft`, the one rules file) and `idleo-runner.service` | The runner (ADR 0035): a root-only socket the agent reaches over `wsl.exe`, which runs, limits and cleans up each job, and refuses to start one unless the rules are loaded. |
| `idleo.slice`, in which all of the above services run | The second wall (ADR 0089): systemd refuses whatever these services send to a private, link-local, metadata or loopback address. The owner's other distributions aren't in it and aren't touched. |
| **Not in it:** an SSH server, a compiler, `sudo`, package caches, documentation, man pages | Nothing a job could use to get out or build something, and a smaller download. |

## Building it

```sh
scripts/build-distro.sh             # dist/distro/idleo-distro-<version>.tar.gz, its .sha256, .manifest.json and .packages.txt
scripts/build-distro.sh --no-cache  # everything again
```

- **Always for `linux/amd64`** (`docker buildx build --platform linux/amd64`): the laptops are x86-64, and the Mac that builds
  this is Apple Silicon, so on a Mac the build runs under emulation and takes a few minutes.
- The version is `agent/distro/VERSION`, the one place it is written.
- Every Ubuntu package comes from the archive as it stood at one moment, `agent/distro/SNAPSHOT` (snapshot.ubuntu.com,
  through apt's `APT::Snapshot`; written into the image as `/etc/idleo-distro-snapshot`). The snapshot server is HTTPS
  only and the base has no CA bundle until it installs Ubuntu's, so apt borrows the pinned builder image's for that one
  layer; every index is still checked against Ubuntu's signing key. While snapshot.ubuntu.com is down a build fails,
  which is the point: nothing changes quietly.
- **Security updates are a deliberate rebuild, monthly:** `scripts/bump-distro-snapshot.sh [moment]` moves `SNAPSHOT`
  (to today, 00:00 UTC, by default), moves the version-pinned Ubuntu packages (systemd, containerd, runc, nftables) to
  that snapshot's and bumps `VERSION` a patch; then build, run `agent/distro/test.sh` and the hostile tests on the new
  image, commit the three files and release.
- The GPU-check image is built first (also `linux/amd64`), `docker save`d and copied in.
- The root filesystem is `docker export`ed and gzipped without a timestamp. The manifest has the version, the base
  digest, every package with its version, the size, the SHA-256 and the build date.
- **Signed as releases are** (ADR 0034): the manifest, which names the tarball by SHA-256, is signed with the release key
  whose public half the image carries (`scripts/release/sign-distro.sh`; the development key unless `IDLEO_RELEASE_KEY` is
  set). `scripts/release/publish.sh` releases only an image that verifies against that release's key, so a changed file or a
  development image never goes out. The installer and the updater import only a tarball with the size and SHA-256 the signed
  release manifest names.
- To move a pin forward (a base, containerd, the toolkit), change it in the `Dockerfile`, build, and run the test.

## Testing it

`agent/distro/test.sh` (`--quick` skips the second build) checks that the image builds; its `wsl.conf` is the repository's;
there is no `sshd`, compiler or `sudo`; the `idleo` user exists, is in no other group and can't log in; containerd and the
NVIDIA container toolkit are the pinned versions and `nvidia-ctk` runs; the runner is the real one, with nerdctl, the CNI plugins and nftables at their pins and the units and rules the repository's; the GPU-check image is baked in for `linux/amd64` with its `nvidia-smi` entry point, the scrub program and
the service that imports it; the compressed
tarball is under 400 MB; and two builds from the same inputs have the same package list. `scripts/check-all.sh` runs it
as the `distro` suite, which downloads a few hundred MB, so there is no CI job for it yet and `--no-distro` leaves it out.

**Reproducibility:** the package list is reproducible, because everything is pinned: the base by digest, the archive by
snapshot, the named packages by version (test.sh builds twice, once with `--no-cache`, and compares). The tarball is not yet
byte-for-byte reproducible (file times and the order of some metadata differ between builds); that isn't asked for yet.

## How the Windows app uses it (ADR 0034)

The tarball is the release feed's `distro`, with its own version, size and SHA-256 in the signed manifest. Setup (and an
update that changes it) runs

```
wsl --import IdleO-<version> %LOCALAPPDATA%\IdleO\wsl\<version> idleo-distro-<version>.tar.gz --version 2
```

then starts the distribution so systemd, containerd and the image import come up, and the agent's self-test checks it
is registered, its `wsl.conf` is ours, the GPU is visible, containerd answers, the GPU-check image sees the GPU and
`verify-lockdown.sh` passes. An update imports the new version beside the old and removes the old one only once the new
app's trial is confirmed. Uninstalling unregisters every `IdleO-…` distribution.

## Still to come

- **The development distribution** (`scripts/build-distro.sh --dev`, `scripts/dev-distro.sh`): the same image with a marker that lets a job run without a GPU, built for the Mac's own architecture (arm64), because containers can't nest under Rosetta; it is how the runner is tested without Windows. Never shipped.
- **Signing** the tarball itself (the release manifest's signature covers its SHA-256 already).
- The first run of this on the Asus (`docs/windows-laptop-test.md`).
