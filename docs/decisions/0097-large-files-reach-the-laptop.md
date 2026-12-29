# 0097. Large files reach the laptop, whatever its line's speed

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

Inputs are downloaded to the laptop before a job starts (ADR 0019, ADR 0022). Read in the code and reproduced:

- The storage client gave every request 120 s from start to end, and each file was one request. A file that needed longer was cut off, deleted and fetched again from nothing, three times: at 100 Mb/s anything over about 1.3 GB, less with four files sharing the line. A part of a file going up (16 MiB) had the same 120 s.
- `max_runtime` was counted from the start of the attempt, so the download came out of the renter's job: a 30 minute job with a 21 minute download had 9 minutes.
- The job's disk was the template's scratch space alone, with the inputs on it: `SessionDisk` asked the host for both, and the spec told the runner only one.
- A start had 3 minutes and the inputs' size at 4 MB/s, whether or not anything was still arriving.

## Decision

**A file is downloaded in ranges** (`jobcore::storage`, the one implementation, used for inputs and for the checkpoint to resume from): 16 MiB each, four at once across the whole attempt, written at their places in a file beside the real one, which gets its name only when it's whole. Every range is signed as it's asked for, from the grant as it is then (ADR 0090), and every one after the first says `If-Match` with the first answer's ETag. Anything but a `206` with exactly the range asked for is refused.

**No limit on a whole download, a limit on silence.** A request that brings nothing for 30 s is dropped and its rest asked for again. There is no count of tries: a download is given up when nothing at all has arrived for 5 minutes. A grant that has run out and a lapsed lease still stop at once.

**A part going up has a time that grows with its size**: 120 s and what 32 KB/s needs for it. Saving what a stopped or failed job made keeps 120 s a part (ADR 0091), so one stuck part can't use the 5 minutes there are.

**A job's maximum runtime is counted from RUNNING**, by the runner and by the agent's backstop. Until then only the lease bounds the attempt. The control plane never counted it: it only passes it on.

**The spec's `scratch_mb` includes the inputs**, from the one function the host's disk need comes from, so an app already installed gets the bigger disk too. The runner adds what ext4 and the encrypted volume's header take on top, so the job can use all of `scratch_mb`.

**A start fails when it stops moving.** Heartbeats carry `staged_bytes` beside the image's `image_done_bytes`; once an agent sends it, the attempt fails `start_timeout` when neither has grown for 5 minutes (`sessions.staging-stall-timeout`). An agent that doesn't send it keeps the old rule. The session's page shows the figure: "Copying your files to the laptop · 3.1 of 14 GB".

## Alternatives considered

- **A longer limit on the whole request.** Any number is too short for some file on some line, and one cut connection still costs the whole file.
- **One resumable request a file.** Simpler, but one connection rarely fills a home line, and a large file waits behind its own stalls.
- **reqwest's `read_timeout` on the client.** In 0.13 it also runs while a request's body is being sent, so it would cut off a slow part going up, which is the fault being fixed. The silence limit is the downloader's own.
- **A count of tries for a range.** A line that drops every few minutes would run out of them while the file is still arriving.
- **The inputs on a disk of their own.** A second disk to make, encrypt, mount and remove, for no gain.

## Consequences

- A download can now take hours, and the lease is what ends one whose host or control plane has gone.
- A stuck part of a checkpoint going up can be waited for up to about 10 minutes before it's tried again, instead of 2.
- An installed app (0.2.0) keeps the 120 s on every request, counts the download against the job's time and reports no figure, until its host updates. It gets the bigger disk, without the room for ext4's tables, so inputs and the whole scratch space together can be about 2% short there.
- `agent/jobcore/src/fakes3.rs` serves ranges and can be slowed, cut or made to answer wrongly, and `scripts/e2e/slow-proxy.py` puts a slow line in front of real storage, for the work that uses the downloader next.
