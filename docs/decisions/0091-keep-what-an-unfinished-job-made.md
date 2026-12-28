# 0091. A job that failed or was stopped keeps what it had made

- **Status:** Accepted (changes ADR 0016 and ADR 0035)
- **Date:** 2026-12-28

## Context

Outputs were uploaded only when a job exited 0. A renter whose fine-tune failed in its last minute, or whose credit ran out, paid
for hours and got a log. The product owner asked for what's in the outputs folder to be kept after a stop and after a failure.

## Decision

**When a session ends with its job unfinished, what's in `outputs/` is uploaded, for as long as there is time, and the renter can
download it.**

- **When:** the job exited with an error, ran out of memory, disk or time, or was stopped by its renter, its credit or its cap.
- **Not when:** the session goes on elsewhere (its owner came back), its lease lapsed, it was stopped at once (`--no-checkpoint`,
  an admin's stop), or it ran software that isn't allowed.
- **Never `outputs/_COMPLETE`.** The marker means the job finished, and the control plane completes a session by it. A marker the
  job wrote itself is ignored, as before.
- **How long:** at most 5 minutes after a failure (`SAVE_OUTPUTS_FOR` in `agent/jobcore`), and never past 10 seconds before the
  lease ends. After a stop the lease isn't renewed, so the saving has what's left of it. No lease is lengthened for this, so it
  never costs more than the credit already held. If the laptop's owner comes back meanwhile, the saving ends at once.
- **What first:** the smallest files, so that the most of them are saved; before a checkpoint that's still uploading, since the
  session won't be resumed. The log says how many were saved and names those that weren't.
- **The minutes are charged**, as the upload of a finished job's outputs always was, and the docs say so.
- **The stop says so:** the agent's `stop` to the runner has `save_outputs`, false when absent. The runner kills the job 10
  seconds before the agent's own deadline, so the agent sees the saving begin and leaves it to the lease.

`GET /v1/sessions/{id}/outputs` answers for a FAILED session as for a COMPLETED one, with an empty list when nothing was saved.
A renter is warned before they're deleted only if there are some.

## Alternatives

- **A free grace for saving.** Fairer to read, but a job could fail on purpose to upload for nothing, and the host's machine is
  in use all the same.
- **No limit after a failure.** A folder full of leftovers could cost its renter hours.
- **Uploading as the job goes.** It would survive a lost laptop too, but uploads files the job is still writing, over and over,
  on a home connection. Checkpoints are for that.

## Consequences

- A file the job was writing when it ended is saved cut off. The screens and the docs say files may be missing or unfinished.
- A laptop does this from the next app release; one on an older app saves nothing, and its sessions show no outputs.
- The control plane needed no change to its tables or to the agent's protocol.
