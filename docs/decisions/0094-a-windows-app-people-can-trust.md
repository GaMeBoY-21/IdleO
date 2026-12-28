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

## Alternatives considered

- **A cache of its own for each source tree, for releases too.** It would still carry one build's output into the next, and cargo decides what to rebuild from file times. Ninety seconds buys certainty.

## Consequences

- A change to the runner or the protocol needs the image built again before a release, which `own-code.sh image` enforces (raising `agent/distro/VERSION`, as it already must).
