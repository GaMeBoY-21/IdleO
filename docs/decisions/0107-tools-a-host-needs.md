# 0107. Tools a host needs: real earnings, a healthy laptop, no surprises

- **Status:** Accepted
- **Date:** 2026-12-31

## Context

An owner could pause, set hours and read earnings, but not what a job's electricity cost, whether the laptop was as fast
as it should be, what would stop its next job, what IdleO kept on disk, or how to stop everything at once (ADRs 0012,
0023, 0038, 0041, 0058, 0061, 0081, 0087).

## Decision

**What's left.** The owner sets their electricity price a unit (₹8 suggested; only rupees have a suggestion). Each billed
minute keeps the GPU's watts; an estimate adds 40 W for the rest of the laptop, and takes 80 W for a GPU that reports
none. The earnings page shows today, this week, this month and each session, then one line: earned, less our share, less
tax deducted, less electricity, is what's left. It is always called an estimate, and a price below the electricity it uses
is warned about. The website's calculator takes 120 W and ₹8 a unit.

**Healthy, not only present.** The app measures for ten minutes, on mains, with nobody using the laptop: the first
minute, the steady speed, temperature, clocks, power limit and NVML's throttle reasons. Healthy is at least 85% of the
median of laptops with that GPU within 10 W of its power limit, when five or more have been measured, and otherwise the
model's least figure. Otherwise the verdict is heat, battery, power limit, another program, an old driver or slow, each
with what to do. It is measured again after 30 days, a driver or app change, or a job the GPU was held back in. The list
of GPUs shows the steady figure. Three heat stops in 24 hours rest the laptop for 6 hours.

**Health over time.** The control plane adds each minute to a running total in Valkey (one write a laptop a minute) and
writes one row a laptop a day to PostgreSQL, hourly. Never a row a heartbeat. Kept 90 days.

**Checks before renting.** The self-test's whole list runs each day, after a driver or app change and when the owner
asks, while the laptop is idle; a failing one is looked at again hourly. While any fails, the app declines new jobs and
matching leaves the laptop out. The laptop's clock is one of them: within 2 minutes of the control plane's.

**Windows restarts.** While an update's restart waits, the laptop takes only jobs that end before Windows' active hours
do, and none outside them.

**Emergency stop.** In the tray, the window and the host site. It ends jobs at once without a checkpoint and takes none
until the owner turns it back on. The app stores it and obeys it with no internet. Minutes after the last checkpoint
aren't charged, and the job moves or stops as its renter chose. It counts in the laptop's reliability.

**Maintenance.** No new job from a time the owner picks, nor one that couldn't end before it; a running job is saved and
moved, which doesn't count against the laptop. It ends at a set time or by hand.

**Disk.** The window shows what each part takes. Clean up deletes leftover downloads and job files, removes job images no
job needs, and makes the Linux disk smaller by exporting our distribution, unregistering it and importing it again. That
needs no administrator. A note on disk says where it got to, and the app's next start puts the distribution back if it
was cut short. No job is taken meanwhile.

**Demand.** By hour of the owner's day, from bookings only. What a week might bring at chosen hours is how long bookings
asked in those hours ran, shared equally between the listed laptops that could run them, at the laptop's price less our
share. With fewer than 20 bookings it says there are too few.

**When something dies during a job.**

| What dies | What survives | The renter sees | Charged | Left behind |
| --- | --- | --- | --- | --- |
| The agent | The job, in the Linux space; the restarted agent picks it up. If it stays dead, the runner stops the job when the lease lapses | Nothing, or a move to another laptop | Only minutes both witnesses saw | Nothing |
| The runner | Nothing of the job; the next runner removes its containers, addresses and encrypted volume | A move to another laptop | Not the minutes after the last checkpoint | Nothing: a killed job's volume can't be read, its key having died |
| The Linux space | As the runner. If it won't answer for 3 minutes, the job counts as lost | The same | The same | Nothing |
| The tray | The job; the launcher starts the tray again | Nothing | As usual | Nothing |
| The launcher | The job; the next launcher stops the orphaned agent and tray before starting its own | At most a move | As usual | Nothing |
| Windows | Nothing; asked to shut down, the job is checkpointed first. Otherwise the lease lapses | A move from the last checkpoint | Not what was lost | Cleared when the runner next starts |

Before this decision a runner that lost a job reported it as the job's own failure, which charged the renter and didn't
run it again, and a killed launcher left a second agent to fight the first over the laptop's connection.

## Alternatives considered

- **Sparse WSL disks** (`--set-sparse`): they shrink by themselves, but WSL asks for `--allow-unsafe` for them.
- **`diskpart compact`:** smaller copy, no export, but it needs an administrator each time.
- **Shrinking by itself when idle:** removing the distribution without being asked is not something to do unprompted.
- **A heartbeat row in PostgreSQL** for health: about 2,900 rows a laptop a day against one.
- **An earnings estimate from the fleet's average:** it isn't from requests, and it would promise what nobody asked for.

## Consequences

- A check that fails wrongly takes a laptop out until it passes; the window says which and what to do.
- Electricity is an estimate from the GPU's own reading and a stated allowance, not a meter.
- Open question: what an owner's laptop really draws beyond the GPU. 40 W is stated, not measured.
- Only a real laptop shows that export and import keep the distribution working, that Windows' restart marks and active
  hours read as expected, and what NVML reports about throttling (docs/windows-laptop-test.md).
