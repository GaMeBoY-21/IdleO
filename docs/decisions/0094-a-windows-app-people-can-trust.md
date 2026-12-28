# 0094. A Windows app people can trust: its own code, signed, never downgraded, never too old

- **Status:** Accepted
- **Date:** 2026-12-29

## Context

Hosts install a program on their own laptop and let it update itself. ADRs 0033, 0034 and 0061 built the feed: one manifest signed with Ed25519, every file's size and SHA-256 in it, newer only, an update that waits for an idle laptop and is rolled back by itself. An outside review asked what was still open. Each point was checked against the code on 28 December 2026.

## Decision

### A release holds only its own code

BuildKit's cache mounts are shared by every build on a machine, and `--no-cache` doesn't empty them: one worktree's Linux image once picked up another's runner.

- The released image compiles the runner with no cache mount at all (`agent/distro/Dockerfile`, `RUNNER_BUILD=clean`, the default). Only the development image and the runner's quick loop keep a cache, one for each source tree.
- The image's context holds only the files git lists, committed or new.
- The image says which commit its runner is from (`/etc/idleo-runner-commit`, and `commit` in its manifest): the last commit that touched what the image is built from, `-dirty` if the files differ from it.
- A real release is built only from a clean checkout of main, with an image whose commit is this checkout's, and Windows programs compiled into a target folder emptied first (`scripts/release/own-code.sh`, `own-code-test.sh`). A new rollout share of an already built release needs none of this.

A clean runner build takes 97 seconds on the development Mac, under emulation.

### Signing, once there's a certificate

The old script wanted a private key in a file, which no authority sells any more (since June 2023 a code-signing key lives in certified hardware or a signing service).

- One command, `sign-windows.sh`, signs with jsign, and one setting says where the key is: `IDLEO_SIGN_WITH=token` (a PKCS#11 USB token) or `cloud` (the service's name). No PIN or password is ever an argument or committed.
- Every program we ship is signed and RFC 3161 timestamped: setup, the launcher (whose copy is the uninstaller), the agent, the host agent, the tray, and any DLL, found by content, not name.
- A second tool, osslsigncode, checks each file before anything is published: signed, unchanged, trusted, timestamped, by `IDLEO_SIGN_PUBLISHER`. Publishing fails otherwise, also for a new rollout share.
- The whole route runs against a software token and a test certificate in a container (`sign-windows-test.sh`); only the real certificate, its authority and a real signing service are missing.
- Which certificate to buy is compared in docs/runbooks/going-online.md: Certum's cloud certificate, as an individual now.

### Downgrade and tampering

The server holds no key that changes a program, so a broken-into server can offer only what the offline release key signed, and only forward.

- An installed app refuses a manifest signed by another key, or not newer than itself (an old one, or a replay), a file whose size or hash differs, and a manifest whose file names don't carry its own versions (the control plane refuses that one too).
- Downloads are checked again when an idle moment comes. Right before the switch, after the new version's self-test, the new folder must hold exactly the release's files: a program changed on disk, or a DLL dropped beside one, stops it.
- **Signed programs demand signed successors.** A running program that carries a signature lets only programs Windows trusts, timestamped, by the same publisher replace it (`WinVerifyTrust`, `idleo_release::signature`): the updater before it runs anything new and again before the switch, the launcher before it swaps itself. An unsigned one asks nothing, so development and the pilot are unchanged. A change of publisher is announced by an earlier release (`IDLEO_SIGN_NEXT_PUBLISHER`).
- **No command can run another program.** The server's messages and every place the app starts a process are two lists a test holds (`agent/agent/tests/server_commands.rs`). One hole was found and closed: the address to approve a link came from the server and went straight to `explorer.exe`, which starts a program as readily as a page. Only a web page's address is opened now.

What this doesn't close: a program the host's own Windows account runs can still replace the files after the last check (a per-user install is writable by that user, and such a program could do worse). A release that was stopped is still a signed, newer release, so a broken-into server could offer it again until a newer one is out.

### Published hashes

Each real release has a record in the repository, `docs/site/releases/<version>/`: the signed manifest and its signature, `SHA256SUMS` of every file (the programs inside the zip too), the day, and what changed, written by hand before publishing. `publish.sh` writes it after the upload and refuses to publish a committed version again. The website's build draws `/releases/<version>/` from it and refuses a record whose manifest the release key didn't sign or whose list lacks the manifest's hashes. The release workflow makes the GitHub release from the same files, after checking that the feed's files are exactly the listed ones: so the site, GitHub and the feed agree or the release isn't made.

What it doesn't prove: the website and GitHub are both ours, so someone who held the repository and the release key could write all three. The hashes catch a swapped or damaged download, not a publisher gone bad.

### Which versions get jobs

One judge, `hosts.AgentVersions`, puts every version in one of four states, asked at each heartbeat, lease renewal and update offer; the console's Fleet page shows them.

| State | When | What it does |
|---|---|---|
| current | the newest release that reached every laptop (100%), or newer | gets jobs |
| supported | the two releases before it (architecture rule 8) | gets jobs, updates when idle |
| must update | older than those, older than `agentgateway.minimum-agent-version`, or marked | no new job; a running one finishes |
| blocked | marked | no jobs; a running one's lease isn't renewed, so it goes on elsewhere; it connects only to update |

- Until three releases have reached every laptop, only the oldest supported version and the marks refuse anything.
- A mark (`hosts.agent_versions`) is an admin's: permission `versions.mark`, a second factor, another admin's approval, a reason in the audit log, and words in plain language for the version's hosts. They read them in the tray (`HostStatus.update_notice`), on the host site and in one notification.
- A laptop that takes no jobs is offered the newest release without waiting for the 5/25/50/100 steps, within the share the release was signed for, and never while its rollout is paused. A blocked release is offered to nobody.
- An update that rolls back to a blocked version changes nothing: it gets no jobs and, having rolled that release back, is told to download the app again.

The judge reads the marks and the releases at most every 10 seconds, so another instance of the control plane follows within that.

## Alternatives considered

- **A cache of its own for each source tree, for releases too.** It would still carry one build's output into the next, and cargo decides what to rebuild from file times. Ninety seconds buys certainty.

- **osslsigncode for signing too.** It signs with a PKCS#11 token, but not with the cloud services, most of which give no PKCS#11 library on a Mac.
- **Committing the publisher's name.** For an individual it is personal data.
- **A minimum version alone**, raised for a bad release. It can't block one version while older ones work, and needs a deploy.

## Consequences

- A change to the runner or the protocol needs the image built again before a release, which `own-code.sh image` enforces (raising `agent/distro/VERSION`, as it already must).
- A bad release is stopped by pausing its rollout (no more laptops get it) and, if it mustn't run, blocking it.
