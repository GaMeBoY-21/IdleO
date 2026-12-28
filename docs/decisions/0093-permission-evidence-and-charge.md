# 0093. Permission, evidence and charge are three separate things

- **Status:** Accepted (corrects words in ADR 0005 and ADR 0017)
- **Date:** 2026-12-28

Sources:
- ADRs 0005, 0016, 0017, 0035, 0038, 0081, 0087, 0090
- NVIDIA, CUDA on WSL user guide: https://docs.nvidia.com/cuda/wsl-user-guide/index.html

## Context

A minute is charged when two records agree: the laptop's app reported it, and the control plane had leased the session to that laptop for all of it (ADR 0017). Our words made more of that than it is. ADR 0005 wrote as if neither side could inflate a bill, and ADR 0017 as if two independent records agreed that work was done.

They aren't independent of the host. **The lease witness shows that the job was allowed to run and that the laptop was connected. It doesn't show that the job ran.** The laptop's app sends the reports, and it's the laptop's heartbeats that keep the lease renewed. The app runs on the host's own computer, so a host who changes it can keep both records going for work it isn't doing. Without hardware that proves what it runs, which gaming cards don't have, nobody can prove from outside that a GPU did a calculation.

So we say what each record is, collect better evidence, and keep evidence away from the money.

## Decision

### What does each job today

| | What it answers | Where | Whose word |
|---|---|---|---|
| **Permission** | May this laptop run this session now? | `sessions`: `LeaseRenewals` sends leases, `LeaseBook` keeps what was sent | Ours, by our clock |
| Local expiry | Has permission run out while we can't be heard? | The agent's supervisor, and again the runner, each on a clock that no one can set (`LeaseClock`) | The laptop's app |
| Start and stop | Is the container running? | `idleo-runner` in the Linux distribution | The laptop's app |
| Telemetry | How busy and how hot is the GPU? | The agent, from NVIDIA's NVML library on Windows, not from inside WSL, where NVIDIA's guide says GPU use can't be read | The laptop's app |
| **Metering** | Which minutes have both records? | `metering`: `UsageRecorder` for the app's minutes, `Witnesses` for the lease's | Both |
| **Evidence** | What else says it ran? | `trust`: `SessionEvidence` and `TestJobs` | Storage's, ours, and the laptop's app |
| **Charge** | What does it cost? | `metering` settles, `billing`'s `Ledger.post` moves the money | Ours |

Two records agreeing is the **agreed way of counting minutes**. It keeps a bill inside the time we allowed, inside the renter's cap, and counted once. It isn't proof of what the GPU calculated, and nothing we write says it is.

### Evidence

`trust` keeps it, reading `sessions` and `metering` only through their public types. **Nothing in it creates, raises or changes a charge.**

1. **What storage received.** When a session is settled, each attempt's logs, checkpoints and outputs are listed once: how many files, how large, the first and last arrival, by storage's own clock.
2. **What the laptop's app said:** the charged minutes, and how many of them it reported at no GPU use.
3. **Our own test jobs.** An ordinary "Run your code" job booked by an ordinary renter account of ours, at the laptop's own price, through the ordinary path, and paid for. It multiplies random matrices of small whole numbers, which 32-bit floats do exactly on any GPU, and keeps the rows whose hash falls under a limit. The control plane works out 64 of those rows again, in about a second, and looks at how long it took.
   - One before a newly approved laptop opens to renters, then one at a random time 4 to 10 days after the last.
   - Never in the owner's private hours, never while a renter waits for a GPU, never past a day's money.
   - The laptop is never told, and nothing its owner can read or export says which job was ours.
   - Off until there's a published job image, an account and a daily cap (docs/runbooks/test-jobs.md).
4. **Four signals for a person**, in the abuse queue, about the laptop and never about its renter:

   | Signal | When | What happens by itself |
   |---|---|---|
   | `test_wrong` | A test's answer is wrong, or missing from a job that ended | New jobs stop, and the laptop's unpaid earnings are held, until an admin decides |
   | `test_slow` | The right answer, impossibly slowly for that GPU | The same |
   | `no_trace` | 10 or more charged minutes with no log line, checkpoint or output in storage | Nothing |
   | `gpu_idle` | 10 or more charged minutes, all at no GPU use, in a job that asked for a GPU | Nothing |

5. **A session's admin page shows the three as three blocks**: when it was allowed to run, what says it ran, and what it cost.

### What test jobs can't do

- **A changed app that recognises our program can run it honestly and nothing else.** The program is new to nobody who has read this repository. They catch a laptop that never does the work, and a broken one; not a careful cheat.
- **They don't say what did the work.** A fast processor, or another computer, can give the right answer in time for the smallest cards.
- **The first one can be guessed**, because a laptop that isn't open yet has no other job. The weekly ones can't be told apart that way.
- **A laptop that never answers** (the job never finishes, for a reason that isn't its fault) is tried again and not marked. An owner who always loses our jobs shows in its reliability instead.
- **A renter who wants that exact laptop sees "in use"** for the few minutes a test takes.
- **No real GPU has run it.** Its time limit comes from each GPU's published speed. It's on the list for the first real laptop, and the runbook says to try it there before it's turned on.

### Seven questions, and the test that answers each

| Question | Answer | Tests |
|---|---|---|
| 1. A changed app reports every minute and runs nothing. What do we catch? | Not the minutes: with the lease kept alive they're charged. What it leaves or doesn't leave is put before a person (`no_trace`, `gpu_idle`), and a test job it doesn't really run stops the laptop and holds its money. One that also fakes a log and GPU use, and runs our tests honestly, isn't caught by us; its renter sees no result, and reports it. | `SessionEvidenceTests.tenChargedMinutesWithNothingToShowOpenAnItemAboutTheLaptopAndMoveNoMoney`, `TestJobsTests.aWrongAnswerStopsNewJobsAndHoldsItsEarningsUntilAnAdminClearsIt` |
| 2. Forged or future minutes? | A minute that hasn't begun by our clock is dropped, and any other counts only inside a lease. | `WitnessTests.minutesForgedAheadOfOurClockAreDroppedAndTheRestCountOnlyInsideTheLease`, `.reportsFromAnotherAttemptOrOutOfRangeAreNeverStored`, `SettlementTests.minutesWithOneWitnessAreNeverCharged` |
| 3. The renter stops or cancels and the job goes on? | **The lease** isn't renewed from that moment, so it ends within 2 minutes. **The work:** our app stops it within its 60-second grace, and the runner at the lease's end. **The charge** ends when the app says it stopped; if it never does, at the last whole minute of that lease, so 2 more minutes at most. A job cancelled before it ran costs nothing. | `CreditFlowTests.aHostThatGoesOnWorkingAfterAStopIsPaidNothingPastTheLeaseItAlreadyHad`, `LeaseRenewalTests.aCancelledSessionIsNoLongerRenewed`, `HostLossTests.cancellingAStartedSessionTellsItsAgentToStop`, `supervisor::a_runner_that_doesnt_checkpoint_in_time_is_stopped_when_the_grace_ends` |
| 4. The laptop's clock is hours wrong, or jumps? | Nothing changes. Leases and minutes use a clock nobody can set, and a report carries only a minute's number. **This one was wrong for storage:** requests were signed by the laptop's clock, so a wrong one lost the job's logs, checkpoints and outputs while its minutes were charged. They're now signed by storage's clock, read from its answers. | `storage::a_laptop_whose_clock_is_hours_wrong_still_reads_and_writes`, `storage::a_clock_that_jumps_during_an_upload_doesnt_end_it`, `supervisor::after_a_sleep_past_the_deadline_the_first_thing_that_happens_is_the_stop` |
| 5. Reports or heartbeats twice, late, out of order, or after the session closed? | The first report of a minute is kept and the rest change nothing. After a session is closed one goes to a person and is never charged. A heartbeat holds nothing that's billed: it only says the laptop is there. | `WitnessTests.aReportTwiceLateOrOutOfOrderCountsOnceAndChangesNothing`, `.aReportAfterTheSessionClosedGoesToAPersonAndIsNeverAMinute`, `HostLossTests.aHostThatReconnectsStillRunningAnAttemptThatMovedOnIsToldToStopIt` |
| 6. The app is killed mid-minute and takes the job back? | No minute twice. Minutes it had written down are sent again under the same number. The host loses a minute only if it ended while the app was gone. | `supervisor::an_agent_killed_mid_minute_reports_no_minute_twice_and_loses_only_what_ended_while_it_was_gone`, `supervisor::a_restart_sends_what_was_not_acked_and_never_runs_an_ended_attempt_again` |
| 7. The network is cut while the job goes on? | Shorter than the lease: nothing is lost, and the minutes arrive when it's back. Longer: the job stops by itself at the lease's end, and nothing past it is reported or charged. | `supervisor::unacked_usage_is_resent_on_a_new_stream_and_dropped_once_acked`, `LeaseBookTests.renewalsInsideTheLeaseExtendItAndALateOneLeavesAGap`, `supervisor::after_the_lease_lapses_nothing_more_is_reported`, `session_tests::a_lease_nobody_renews_kills_the_job_and_one_that_is_renewed_keeps_it_running`, `WitnessTests.aMinuteTheLeaseDidntWhollyCoverIsNotAliveEvenIfTheAgentReportedIt` |

### Nothing left, however it ends

The hostile suite's `a_session_leaves_nothing_however_it_ends` ends a session six ways: finished, stopped, failed, lease lapsed, runner killed, and the whole distribution cut off. After each it looks for a process, container, mount, loop device, encrypted disk, scratch file, network interface, address, open site, rate limit, own image, registry login, secret, or storage key in any file or process, and checks that no session gets the GPU until its memory has been cleared.

Writing it found five things that a killed runner left behind, each now cleared when the next one starts: sites still open in the firewall and their limits, the private registry's login, the session's address, the renter's own image, and an encrypted disk still open in the kernel. It can't see a real GPU's memory: the clearing itself is hostile test 23, on a laptop.

## Alternatives considered

- **Charge only for minutes with GPU use, or with something in storage.** Both numbers come from the host's own app, so it stops nobody who lies, and it would refuse honest minutes: a job loading data, or one that prints little.
- **Run each job on two laptops and compare.** It doubles every price, and most training doesn't give the same answer twice.
- **Tell hosts about the tests.** Simpler to explain when one fails. A cheat would then need to be honest only when told.
- **Cancel the charge when evidence is missing.** Money would move on a guess. A person decides, and refunds through the ordinary way.
- **A confidential-computing GPU, which can prove what it runs.** Data-centre cards have it. The laptops we rent out don't.
- **Stop the charge at the moment of a stop.** The minutes until an honest app has saved its checkpoint would go unpaid. The limit of 2 minutes is the lease's.

## Consequences

- What we tell people changes: minutes are counted by an agreed method, not proved; and a job that looks wrong should be reported.
- A failed test acts by itself on a host's income, so the queue it opens has to be read the same day (docs/runbooks/abuse.md).
- Test jobs cost real money, a few minutes at each laptop's price, up to the daily cap.
- New personal data: what storage received from each attempt, and each test's result (docs/reference/personal-data-map.md).
- Watch `TestJobsStuck`, and the share of `no_trace` and `gpu_idle` items that turn out honest. If most do, raise the 10 minutes.
