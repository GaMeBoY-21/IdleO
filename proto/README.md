# proto

The shared .proto files that define the agent protocol, compiled for both Rust and Java and checked by buf.

Starts in Phase 1 (compute core), with host agent v0 and the control plane it talks to.

## Layout

A buf v2 module. `buf.yaml` sits here, and package `gpu.agent.v1` sits in `gpu/agent/v1/`:

| File | What it holds |
| --- | --- |
| `agent_gateway.proto` | `AgentGatewayService` (`OpenStream` stream, `RenewCertificate`); the `OpenStreamRequest` and `OpenStreamResponse` envelopes; `Hello`, `Welcome`, `Ack`, `UpdateAgent` |
| `session.proto` | `SessionSpec`, `Credentials`, `StorageGrant`, `CheckpointRef`, session states; `Offer`, `OfferReply`, `StartSession`, `LeaseRenew`, `RefreshCredentials`, `StopSession`, `SessionStatus`, `UsageReport`; `RunningSession`, the one snapshot type shared by `Hello` and `Heartbeat` |
| `telemetry.proto` | `GpuInfo`, `GpuTelemetry`, `Heartbeat`, `OperatingSystem` |
| `enrollment.proto` | `EnrollmentService` (`Enroll`, server-TLS only); `IssuedCertificate`, shared with `RenewCertificate` |

The `.proto` files carry no `java_package`, `go_package` or other language options. Generation sets them later through buf managed mode, once the product name is decided.

The design decisions behind the contract, and how it differs from the design doc, are in `docs/decisions/0007-agent-protocol-v1.md`.

## Commands

Run from this folder:

```
buf lint         # STANDARD + COMMENTS, no exceptions
buf format -d    # must print nothing; buf format -w fixes it
buf build
buf breaking --against '../.git#branch=main,subdir=proto'   # FILE rules
```

CI (`.github/workflows/proto.yml`) runs:
- **On pushes to main:** lint, format and the breaking check against the commit before the push.

It runs only when `proto/**` or the workflow itself changes.

### Code generation notes

No generated code is committed. Each side generates its own when it's built, with default settings. The stream is named `OpenStream` rather than `Connect`, so it doesn't collide with the `connect()` constructor that tonic generates on every Rust client.

## Compatibility rules

**When v1 freezes.** v1 stays open to breaking changes until the first agent build is released. From that release on, these rules apply, and the breaking check on every push (`buf breaking`, `FILE` rules) is the guard.

- **Additive only.** Add new fields, messages, enum values and RPCs. Never change a field's type, name, number or meaning.
- **Removed fields are `reserved`**, both number and name, so they can never come back with another meaning.
- **Never renumber** fields or enum values.
- **The last three agent releases stay supported** by the control plane. `Welcome.minimum_agent_version` and `UpdateAgent` move older agents forward.
- **`buf breaking` with `FILE` rules** guards all of this in CI.

## Delivery and acks

- **`message_id`**, on every envelope, identifies one delivery, as a UUIDv7. A retry reuses it, so the receiver drops duplicates.
- **`command_id`**, on `StartSession` and `StopSession`, is business idempotency. It survives reconnects and outbox re-sends, and a repeated command is acked and never run twice.
- **`Ack.acked_message_id`** names the envelope being acked. An ack means "received and durably recorded", not "accepted". The sender keeps its retry copy until the ack arrives. Acks are never acked.

| Message | Direction | Acked? | Why | What the receiver does |
| --- | --- | --- | --- | --- |
| `Hello` | agent → control plane | No | Answered by `Welcome` | Validated; GPUs and versions recorded, `free_disk_mb` into presence |
| `Welcome` | control plane → agent | No | Sent again on every new stream | The heartbeat interval, limits, and images to fetch ahead |
| `Heartbeat` | agent → control plane | No | The next one is 5 seconds away | Validated; refreshes presence in Valkey, with `free_disk_mb` for the scheduler's disk filter (ADR 0022) |
| `Offer` | control plane → agent | No | Answered by `OfferReply` | Sent by the scheduler through the command queue (ADR 0015) |
| `OfferReply` | agent → control plane | Yes | | Recorded by the scheduler, then acked (ADR 0015) |
| `StartSession` | control plane → agent | Yes | | Queued without credentials; fresh grants minted at each delivery (ADR 0016) |
| `LeaseRenew` | control plane → agent | No | The lease survives three missed renewals | Every 30 s by the instance holding the stream (ADR 0016) |
| `SessionStatus` | agent → control plane | Yes | Kept on disk until acked | Applied by the sessions module, then acked (ADR 0016) |
| `UsageReport` | agent → control plane | Yes | Kept on disk until acked | One of billing's two witnesses: recorded by metering, then acked (ADR 0017) |
| `AbuseSignal` | agent → control plane | Yes | Kept on disk until acked | Recorded by the trust module, then acked (ADR 0038) |
| `StopSession` | control plane → agent | Yes | | Acted on once for each `command_id` (ADR 0016) |
| `RefreshCredentials` | control plane → agent | Yes | | Replaces a running attempt's grants before they expire |
| `UpdateAgent`, `UpdateBlocklist`, `UpdateHostMinimums`, `RunSelfTest`, `HostStatus` | control plane → agent | Yes | | ADR 0034, ADR 0038, ADR 0092, ADR 0061 |
| `SetPause`, `SelfTestReport`, `SelfTestProgress` | agent → control plane | Yes | Kept on disk until acked | Recorded by the hosts module, then acked (ADR 0034) |
| `UpdateResult`, `Leave` | agent → control plane | Yes | An update's state file reports it again; an uninstall waits for its answer | Recorded by the hosts module, then acked (ADR 0034) |
| `SpeedTestRequest`, `SpeedTestGrant` | both | No | Asked again by the next self-test | ADR 0034 |
| `Ack` | both | No | Acks are never acked | Ends the sender's retries |

A message the control plane doesn't know, from a newer agent, is counted and dropped, never acked.

The unary calls: `EnrollmentService.Enroll` is handled (ADR 0010). `AgentGatewayService.RenewCertificate` is handled in a certificate's last 10 days (ADR 0011).

## Time and attempts

- **No message carries an absolute time for the agent to act on.**
  - Spans are `google.protobuf.Duration`.
  - The lease is `lease_ttl`: the agent's deadline is its lease clock at receipt plus `lease_ttl`. A wrong or paused agent clock can't make it stop late. Transit can, by at most the transit allowance, which the control plane waits out before re-matching (ADR 0016). The lease clock keeps counting while the machine sleeps; see below.
  - The one `Timestamp`, `IssuedCertificate.not_after`, mirrors the certificate's own expiry, for display only.
- **Every session-scoped message carries `attempt`.** The control plane acks and then ignores any message whose attempt isn't the current one.
- **`StartSession.minute_index_base`** maps this attempt's first minute onto the session-wide minute index.

## The lease clock

A laptop that sleeps must not run past its lease. Say a lid closes mid-job, the control plane re-matches the job elsewhere, and the laptop wakes 20 minutes later. A clock that paused during sleep would let the old attempt keep running beside the new one. So the agent follows these rules (agent/agent/src/lease_clock.rs and supervisor.rs, ADR 0016).

**1. Deadlines use a clock that keeps counting while the machine sleeps.**
- **Linux:** `clock_gettime(CLOCK_BOOTTIME)`. The man page says it "also includes any time that the system is suspended". `CLOCK_MONOTONIC` "does not count time that the system is suspended", so it's never used for deadlines.
- **Windows:** `QueryPerformanceCounter`. Microsoft's documentation says it returns the ticks since Windows started, "including the time when the machine was in a sleep state such as standby, hibernate, or connected standby". `QueryUnbiasedInterruptTime` excludes sleep, so it's never used.
- **Not Rust's `std::time::Instant`.**
  - It uses `CLOCK_MONOTONIC` on Linux, which stops during suspend, and `QueryPerformanceCounter` on Windows.
  - Rust's documentation says whether suspends count "varies across platforms and Rust versions".
  - So the agent calls the OS clock directly.
- **On Windows hosts, the clock is read in the agent's Windows process, never inside the WSL2 VM.** Nothing documents that the VM's clocks count the host's sleep.

- **macOS (development only):** `CLOCK_MONOTONIC`. Apple's `clock_gettime(3)` says it "will continue to increment while the system is asleep", unlike `CLOCK_UPTIME_RAW`; Linux's `CLOCK_MONOTONIC` doesn't, which is why Linux uses `CLOCK_BOOTTIME` (ADR 0016).
- **The control plane's side:** it records each lease as its send time plus `lease_ttl`. The agent counts from receipt, after the send, so the control plane counts a host as lost only a transit allowance (50 s) after its own record: the most a message can be in flight before the agent's keepalive drops the connection (ADR 0016).

**2. On wake, check every deadline first.** When the OS reports a resume, the agent checks every deadline before doing anything else. It stops each attempt whose deadline has passed.

**3. Deadlines survive an agent restart, but never a reboot.** The job runner holds each attempt and enforces its lease itself, in the Linux space where the job runs (ADR 0035), so a lease runs out on time with no agent there.
- **The agent restarts:** it asks the runner what it holds, with the lease and runtime left on each, and supervises those attempts again. Minutes that passed while no agent was there are never reported. A `StartSession` sent again for an attempt that is still here, or whose end is waiting to be sent, is acked and not run.
- **The machine reboots:** the Linux space restarted with it, so the runner holds nothing and the agent restores nothing. The control plane's lease handles those attempts.
- **What the last run still owed** (statuses, usage reports, abuse signals) is on disk and goes out on the first stream (`agent/agent/src/outbox.rs`).

Sources:
- clock_gettime(2): https://man7.org/linux/man-pages/man2/clock_gettime.2.html
- Linux boot_id: https://docs.kernel.org/admin-guide/sysctl/kernel.html
- Acquiring high-resolution time stamps: https://learn.microsoft.com/en-us/windows/win32/sysinfo/acquiring-high-resolution-time-stamps
- Interrupt time: https://learn.microsoft.com/en-us/windows/win32/sysinfo/interrupt-time
- Win32_OperatingSystem: https://learn.microsoft.com/en-us/windows/win32/cimwin32prov/win32-operatingsystem
- Rust's std::time::Instant: https://doc.rust-lang.org/std/time/struct.Instant.html
- Apple clock_gettime(3): https://opensource.apple.com/source/Libc/Libc-1244.1.7/gen/clock_gettime.3.auto.html

## Storage layout

Jobs move data through S3-compatible object storage (R2 today). There are no pre-signed URLs. Each attempt gets short-lived credentials (`StorageGrant`), scoped to prefixes and enforced by storage, and the control plane refreshes them with `RefreshCredentials`. One bucket holds:

```
uploads/{upload_id}/
  files/{path}               a renter's upload, a session's input (ADR 0019, ADR
                             0022): a folder of files, or one, each at its path,
                             every segment only letters, digits, ".", "_" and "-";
                             agents can only read it, through the read grant
  pieces/{path}/{n}          the same file in pieces of InputRef.piece_bytes (ADR
                             0104), n from 1 as 5 zero-padded digits, each
                             readable as soon as it lands
sessions/{session_id}/
  attempt-{n}/               one folder per attempt; only attempt n can write here
    checkpoints/
      {seq}/                 one folder per checkpoint, seq = 1, 2, 3 ...,
        ...                  written as 8 zero-padded digits (00000001)
        _COMPLETE            completion marker, written last
    outputs/
      ...
      _COMPLETE              completion marker, written last
    logs/
      {seq}.log              the job's output, one chunk each, seq = 1, 2, 3 ...,
                             written as 8 zero-padded digits (00000001.log)
speedtest/{host_id}/
  probe                      the self-test's speed check (ADR 0034): 32 MB the
                             agent writes and reads back, overwritten each time,
                             through a grant (SpeedTestGrant) for this folder only
```

The control plane writes `uploads/` itself, through pre-signed links the renter's client PUTs to: one multipart upload per file, or one PUT per piece, its exact length signed, for an upload kept in pieces (ADR 0104); nothing an agent holds can write there. An upload belongs to its renter, not to one session: it's kept in their My files, so the same model can be several sessions' input. Uploads made before folders (ADR 0022) keep their one file at `uploads/{upload_id}/{name}`; `InputRef.prefix` names whichever folder a file is in.

### Grants

Each attempt gets exactly two grants, inside `Credentials`:

| Grant | Permission | Prefixes |
| --- | --- | --- |
| `attempt_grant` | read-write | `sessions/{session_id}/attempt-{n}/` |
| `read_grant` | read-only | `uploads/{upload_id}/`, the folder of each upload in `StartSession.inputs`, and the folder of `StartSession.resume_from`, if any; absent when there's none |

An attempt can't write its input or another attempt's folder. That's fencing enforced by storage, not just by the agent behaving.

### Rules

**Completion markers**
- `_COMPLETE` is written last, after every other file in the folder has uploaded.
- It's a JSON manifest that lists each file's path, relative to the folder, and its size in bytes.
- A folder without `_COMPLETE` doesn't exist as far as resume or outputs are concerned. A crash mid-upload leaves no usable half-checkpoint.

**Checkpoints**
- Each checkpoint goes in a new folder, numbered one higher than the last.
- A completed checkpoint folder is never overwritten or deleted by the agent. A bad checkpoint can never destroy the last good one.
- Old checkpoints are cleaned up by the control plane, 7 days after the session ends.

**Resume**
- The control plane picks the checkpoint to resume from: the newest folder that has `_COMPLETE`, has every file it lists at its size, and hasn't been set aside as damaged or as one a later try failed on (ADR 0095).
- It names the checkpoint in `StartSession.resume_from` (prefix and seq). The runner checks each file's SHA-256 as it downloads: `resume_checkpoint_damaged` if what storage holds isn't what was saved, `resume_checkpoint_missing` if it couldn't get it.
- `SessionStatus.latest_checkpoint_seq` reports the agent's newest completed checkpoint. The control plane checks the marker before trusting it.

**Outputs**
- A job's outputs are complete only when `outputs/_COMPLETE` exists.
- The agent reports `SESSION_STATE_SUCCEEDED` only after writing it.
- A job that failed, or was stopped with `checkpoint_first`, has what there was time to upload under `outputs/`, and never the marker (ADR 0091): its files can be downloaded, and are never taken for a finished job's.

**Inputs** (ADR 0019, ADR 0022)
- A template names its inputs (`model`, `data`); renters bring their own model, data and code, and we never supply a model.
- `StartSession.inputs` lists every uploaded file the job reads, one `InputRef` each: its folder, its path inside it, its size, and its `slot`, the input it belongs to. The agent (the job runner, for a container) downloads each into the attempt's scratch folder, `input/{slot}/{name}`, keeping the path, while PREPARING, before minute 0. It checks each size and writes an empty file without downloading. It downloads in ranges, however long that takes, and fails the attempt with `input_unavailable` only when asking again can't help or nothing has arrived for 5 minutes (ADR 0097). An attempt on another host stages it again from storage.
- A file kept in pieces has `InputRef.piece_bytes` set and may still be arriving. `StartSession.pieces` names the pieces in storage as it's sent; `InputPieces` brings the rest, in batches, and every one again after a reconnect. The agent fetches each, checks its length and SHA-256, and writes it at its place; a bad piece is fetched again, and after three the attempt fails with `input_damaged`. It doesn't fetch a piece it has already checked. The job starts when every file is complete. Only an agent whose `MachineInfo.takes_input_pieces` is true is given one.
- While it downloads them, and the checkpoint to carry on from, each heartbeat's `RunningSession.staged_bytes` says how many bytes have arrived, 0 as it begins. Once an agent has said it, the control plane fails the start (`start_timeout`) when neither it nor `image_done_bytes` has grown for 5 minutes; for an agent that doesn't send it, the time allowed grows with the inputs' size.
- `SessionSpec.scratch_mb` includes room for the inputs, which are on the job's disk, and `max_runtime` is counted from RUNNING.
- The job finds each uploaded input's folder as `SESSION_INPUT_{NAME}_DIR` (`/work/input/{name}/`) in `SessionSpec.env`.
- A link input is never in `StartSession`: it's only `SESSION_INPUT_{NAME}_URL` in `SessionSpec.env`, and the job fetches it inside its sandbox, where private networks are blocked. The agent runs outside the sandbox and could reach the host's home network, so it never fetches a renter's link.
- `StartSession.input` (field 10), the one file of a session from before inputs had names, is deprecated and no longer sent.

**Secrets** (ADR 0088)
- `Credentials.secrets` in `StartSession` carries the values the job gets, put there as the message is sent: the outbox and the offer have none. They're never logged, never written to a disk and never sent back.
- `StartSession.secret_count` says how many there should be. An agent that finds fewer refuses the start, so a job never runs without a secret its renter chose.
- `MachineInfo.takes_job_secrets` says the agent and its runner know how to give them to a job. Without it a session with secrets isn't offered.

**Logs** (ADR 0019)
- The agent uploads the job's output in chunks through `attempt_grant`, every 5 seconds or every 64 KiB, at most 10 MiB per attempt, and never lets a log upload block, slow or fail the job.
- `RunningSession.latest_log_seq` (in heartbeats) and `SessionStatus.latest_log_seq` report the highest chunk uploaded. The control plane keeps it per attempt, only ever raises it, and reads only the chunks it names, so it never lists storage. The last chunk is flushed before the terminal status is sent.

**Downloads**
- Inputs are read through `read_grant`, not separate URLs. The read grant is needed for resume anyway, so each job uses one storage mechanism, not two.
- `registry_token` stays a plain token, because it's used once, to pull the image when the attempt starts.

