# 0095. A checkpoint contract that holds for any job

- **Status:** Accepted
- **Date:** 2026-12-29

## Context

A job runs on a laptop that can vanish: its owner comes back, Windows restarts, the network goes. ADR 0016 gave checkpoints a storage layout, ADR 0017 stopped charging the minutes after the last one, ADR 0087 let the renter choose between moving and stopping. An outside review found the contract unwritten and these gaps: a job with no checkpoint was always started again, even if running it twice did harm; nothing checked that the next laptop could hold the job; a checkpoint damaged in storage failed the session; a resumed job that crashed at its start could repeat; Windows restarting or sleeping, and a lease running out, gave the job no warning.

## Decision

**Version 1 of the contract** is what [Writing a job](../site/writing-a-job.md) tells renters. In short:

| Part | Rule |
| --- | --- |
| Folder | `$SESSION_CHECKPOINT_DIR/<n>/`, `n` a whole number going up; regular files only |
| Complete | an empty `_DONE`, written last, by the job; `_COMPLETE` (every file's size and SHA-256), written last, by the runner |
| Variables | `SESSION_CHECKPOINT_DIR`, `SESSION_RESUME_DIR` (a later try only), `SESSION_CHECKPOINT_INTERVAL` (seconds), `SESSION_SAVE_NOW_FILE` (the file whose appearance means save now) |
| Stop | SIGTERM, then about a minute |
| Metadata | `idleo-checkpoint.json`, optional: `contract`, `step`, `memory_used_mb`, `cuda`, `frameworks`. The job's word: shown, and used only to ask more of the next laptop |
| Size | up to the scratch disk; no per-file limit that matters (16 MiB parts) |
| Kept | every complete one until 7 days after the session ends |

**Three kinds of job**, said before renting and on the session's page (`jobKind`):

- *resumable*: it has saved a complete checkpoint, or its service always does (`always_checkpoints` in the catalog: Fine-tune);
- *restartable*: it has none and starting again is safe: the service says so (`restartable`), or the renter does;
- *not repeatable*: the renter chose to stop if the laptop is lost. It is never started again.

Code we know nothing about (the renter's own code or image) that says nothing is none of the three until it saves: if its laptop is lost first it ends (`ends_if_lost`), uncharged for that laptop. A job that never started running is matched again whatever its kind: it has done nothing yet.

**Fitting the next laptop.** A later try needs the GPU memory asked for or, if more, what the job said it used; a driver for the CUDA it was built for (the image's, or the checkpoint's); scratch disk for the inputs and the checkpoint; and runs the image digest the first try ran. When none fits it waits `rematch-wait`, then ends and says why.

**Integrity.** The control plane only picks a checkpoint whose marker is up and whose listed files are all there at their sizes. The laptop checks each SHA-256. A damaged one is set aside for good and the one before it is used (`resume_checkpoint_damaged`), said in the log. A later try that fails within 10 minutes of running, before saving anything of its own, gets one retry from the checkpoint before it; then the session ends (`resume_failed`). A checkpoint the laptop couldn't download isn't set aside: the retry takes it again.

**Asking before an expected end.** The owner coming back, heat, the schedule, a metered connection, a full disk, Quit, credit running low and the renter's Stop already sent SIGTERM with a grace. Added: Windows ending the session or suspending (a hidden window hears `WM_QUERYENDSESSION` and `PBT_APMSUSPEND`; Windows gives seconds, not the minute); and a lease with 3/8 of its time left unrenewed, which puts `_save_now` in the job's folder and takes it away when the lease is renewed. It is a request, not a stop: a network that blinks must not end a job.

**The helper.** `idleo.checkpoint` (no dependencies, works anywhere) and `idleo.torch_checkpoint` (model, optimizer, scheduler, scaler, random states, place in the data) are in the Python package, and the job image holds those two modules and `__init__.py`. `agent/images/pytorch/tests/resume.py` runs the PyTorch, Trainer and Lightning examples on fresh containers through kills and compares their losses with an unbroken run.

**Money** is unchanged: the two witnesses, the waiver of minutes after the newest complete checkpoint, the price and the spending cap across all tries.

## Alternatives considered

- **Start every lost job again** (what there was): a job that writes somewhere outside would do it twice.
- **SIGTERM when the lease runs low:** a job that exits on SIGTERM would be ended by a short network blip.
- **Snapshot the process or the GPU:** tied to one driver and GPU model, and no laptop matches another.
- **Keep only the newest checkpoint in storage:** nothing to fall back to when it's damaged.

## Consequences

- A renter's own code that saves nothing now ends when its laptop is lost, unless they say it may start again. Code written for the old behaviour sees the difference.
- A file whose bytes are wrong but whose size is right is found only on the laptop that downloads it, after the earlier try's minutes were settled against it. Those stay as charged; a report to us can give them back.
- The newer job image and catalog pin must be published for the helper to reach renters.
- Open question: how long Windows really waits on a restart or a lid close with a job running (docs/windows-laptop-test.md).
- Open question: whether a job that runs to its longest time should be asked to save first; it is killed without warning today.
