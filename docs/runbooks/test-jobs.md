# Our own test jobs, and doubts about a laptop

What to do about the small jobs we run on hosts' laptops to check their answers, and about a review whose subject is a laptop
(ADR 0093).

**What they are.** "Run your code" with a short PyTorch program: it multiplies random matrices with exact answers, for about a
minute and a half, and saves a file. The control plane works out part of the same answer itself and compares. It's booked by an
ordinary renter account of ours, through the ordinary booking, at the laptop's own price, and its host is paid for it. The
laptop is never told, then or later: **never tell a host which job was ours**, and never confirm a guess.

**When they run.** On a newly approved laptop before any renter can use it, and on each open laptop at a random time 4 to 10
days after its last one. Never while the owner has paused it or keeps it for themselves, never while a renter's session waits
for a GPU (a weekly one that is running then is stopped), and never past the day's money.

**What a pass shows, and what it doesn't.** Something computed the right answer, in the time a GPU of that model needs. It
isn't proof of any other job: an owner who changes the app can recognise our program and run only that one honestly, and a fast
machine can answer for a slow card.

## Turning them on

They're off until all three are true:

1. **The job image is published** and "Run your code" is offered (docs/runbooks/job-runner.md).
2. **An account books them.** Sign up a renter account with an email of ours, like any renter's, give it credit
   (docs/runbooks/granting-credits.md), and note its user id. Nobody uses it for anything else. A username that says IdleO
   would tell hosts whose job it is.
3. **The settings name it**, in `controlPlane.settings` of `deploy/clusters/production/idleo/values.yaml`:

   ```
   TRUST_TEST_JOBS_ACCOUNT_ID: <the account's id>
   TRUST_TEST_JOBS_DAILY_CAP: "20000"
   ```

   The cap is the most the jobs of any 24 hours may cost together, in minor units of the account's currency (20000 is ₹200).
   Each is counted at its most, 12 minutes at the laptop's price, though most take 3: at ₹60 an hour that is ₹12 a job, so ₹200
   covers 16 laptops a day. Leave either out, or make the cap 0, to turn them off: a laptop still waiting for its first is then
   opened by activating it again.

**What they cost** is a renter's price for a few minutes, from the test account's credit. Top it up before it runs out: with
none, new laptops wait and `TestJobsStuck` says so after a day.

**Try it on a real laptop first.** The program's time is set from the GPU's published speed; no real laptop has run it yet
(private notes, the laptop list). Before turning it on for every host, run it on one of ours of each GPU class.

## A test failed

It opens an item in **Abuse** about the laptop, not about a renter:

| Signal | It means |
| --- | --- |
| Test job: wrong answer | The file's numbers aren't the answer, there was no file, or the program ended with an error |
| Test job: too slow | The right answer, but in more than 3 minutes, or none in 10 |

From that moment the laptop gets no new jobs and everything it has earned and hasn't been paid is held. A job already on it
finishes. The owner sees "Jobs stopped: no new jobs, and your earnings wait, while we check this laptop".

1. Open the session from the item. **Evidence** says how long the test took, and what storage received.
2. Look at the host's page: its self-test, its speed, its temperature, how often it fails renters' jobs. An overheating laptop is
   slow; failing GPU memory gives wrong numbers.
3. Ask the owner about the laptop, without saying which job it was: "Results from your laptop looked wrong. Is anything else
   using its GPU, or has it been overclocked?"
4. Decide:
   - **Clear**: it gets jobs again and its earnings are let go. Another test follows within a day. Nothing is refunded.
   - **Confirm**: the finding stands and the laptop stays stopped. For someone who cheated, enforce on the owner's account
     (docs/runbooks/admin-handbook.md), and refund the renters it cheated from their sessions.

One failure is a reason to look, not a verdict.

## The other two signals

| Signal | It means |
| --- | --- |
| Nothing in storage | 10 or more charged minutes, and no log line, checkpoint or output reached storage |
| GPU not used | 10 or more charged minutes, all with no GPU use, in a job that asked for a GPU |

They stop nothing, hold nothing, and tell nobody. Both have honest causes: a program that prints nothing and failed at the end,
or one that ran on the processor by mistake. Look for the same laptop again and again with different renters.
**Clear** closes it; nothing is refunded by it. If the renter was cheated, refund the session from its own page.
