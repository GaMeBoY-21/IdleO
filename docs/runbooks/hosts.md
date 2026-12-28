# Activating and suspending hosts (by the product owner)

The admin console (docs/runbooks/admin.md, Hosts) does the same through the same service, from a browser, and can also revoke a host's certificates.

A host only gets work once it's **active** (ADR 0015). Setup's self-test measures its GPU and checks its sandbox, an admin approves it, by command or in the console, and once our test jobs are on (docs/runbooks/test-jobs.md), one small job of ours with a known answer must pass on it before any renter can use it: the approved laptop stays **pending** and opens by itself when it does. Approving is recorded the same way free credit is granted (docs/runbooks/granting-credits.md):
- every change is an append-only row in `hosts.status_changes`, saying who, why, from and to, and when;
- asking for a status the host already has changes nothing.

## How a laptop joins (ADR 0032)

The owner installs the agent and runs `idleo-agent link`. It asks the control plane for a link, opens the web app's `/link/<id>/` page in the owner's browser (or prints the address with `--no-browser`) and waits. The owner signs in, checks the laptop's name and GPU, sets a price and presses "Approve and start earning"; the agent then collects its ticket, enrols, and connects. Nothing is typed in by hand.

- A link lives 10 minutes. After that, or after "This isn't my laptop", the agent exits (3 expired, 2 denied; 4 is the network, 0 linked) and the owner runs `link` again.
- The new host is **pending** until an operator activates it, as below, unless `hosts.auto-activate` is true (`HOSTS_AUTO_ACTIVATE`; false by default, and for the pilot). The owner's Hosting tab says it is being checked.
- Each approval and denial is an audit row (a link that just expires leaves none). `idleo-agent enrol --code` still works and is for operators.
- If the page opens on the wrong address, `HOSTS_LINK_WEB_APP_URL` is the base of the link: the host site's (ADR 0058; `http://localhost:3003` locally); production refuses plain HTTP and localhost. The host site must also serve `/link/<anything>/` with `/link/index.html` (`dist-host/rewrites.json`, docs/runbooks/deployment.md). A link opened on the renter app's address is sent on to the host site's.
- Locally: `./start.sh --link-demo` starts a third fake laptop that links this way and prints the address to open.

## Before activating

The command refuses a host unless all three of these hold:

1. **Its agent enrolled,** and the host has a valid certificate that isn't revoked.
2. **Its owner published a listing** (`PUT /v1/hosts/{id}/listing`):
   - the batch price per minute, at least 1 paisa;
   - a GPU temperature cap between 60 and 95 °C.
3. **Its agent connected at least once,** so the control plane knows its GPUs, and at least one of them isn't gone.

An active host is available whenever it's online and idle, inside the hours its owner set on the machine (ADR 0061).

## The commands

```
OPERATOR=<handle> <control plane> --spring.profiles.active=<prod or local>,ops \
  activate-host --host <host id> --reason "<why>"

OPERATOR=<handle> <control plane> --spring.profiles.active=<prod or local>,ops \
  suspend-host --host <host id> --reason "<why>"
```

- **Locally**, from `control-plane/`, against the `scripts/e2e/agent-online.sh --keep-running` stack:
  ```
  COMPOSE_PROJECT_NAME=idleo-e2e OPERATOR=nikki ./mvnw -q spring-boot:run \
    -Dspring-boot.run.profiles=local,ops \
    -Dspring-boot.run.arguments="activate-host --host <host id> --reason 'Pilot host'"
  ```
- **In production:** `OPERATOR=nikki java -jar control-plane.jar --spring.profiles.active=prod,ops activate-host …`, on a control-plane machine with the deployment's environment.

**Output and exit codes:**
- It prints `host <id>: pending -> active, by nikki`, or `host <id> is already active; nothing changed`.
- Exit codes are 0 done, 2 a bad command line, and 3 refused (with what's missing).

## Our own test machine (ADR 0069)

The smoke test (`scripts/go-online/smoke.sh`) proves production end to end with a machine of GitHub's and a simulated GPU, which production otherwise refuses. Before that machine first connects, the smoke test marks its host as our own test machine:

```
OPERATOR=<handle> scripts/go-online/cluster.sh scripts/k8s/ops.sh \
  test-machine --host <host id> --renter <user id> --reason "<why>"
```

- Only a host that's pending, has never connected and has no GPUs can be marked, so a real laptop never becomes one.
- Its simulated GPU is let in, and only the jobs of the account named by `--renter` are ever offered to it.
- It's an audit row (`host.test_machine`), like activating. The smoke test removes the host again at the end.

## Suspending

A suspended host gets no new work, and its agent is refused (`PERMISSION_DENIED`) at its next connection, after which it retries every 10 minutes (ADR 0011, ADR 0012). To bring it back, activate it again: the same checks apply.

## A GPU speed that waits for you (ADR 0087)

A laptop's full self-test measures how fast its GPU calculates, and renters see it. A figure outside what that model can do
(`api/gpu-speeds.json`), or for a model that file doesn't name, is held: renters see "Not measured yet", and the laptop is in
the **Host quality** queue. Open it in the console, Hosts, and read the GPUs table: the speed, when, and why it was held.

- **Far too high:** nothing real passes the ceiling, so somebody changed the app or the file is wrong. Keep it hidden, and look
  at the owner's account.
- **Far too low:** usually a laptop on battery saver or badly hot. Keep it hidden; its next full self-test measures it again.
- **A model the file doesn't name:** if the figure looks right beside its neighbours, show it, then add the model to
  `api/gpu-speeds.json` with its CUDA cores from NVIDIA's page.

## Checking

Read-only:

```sql
select host_id, from_status, to_status, reason, changed_by, created_at
from hosts.status_changes order by created_at desc limit 10;
```

The owner sees the status, the listing, `online` and the GPUs in `GET /v1/hosts/{id}`.

## What an owner can do for themselves (ADR 0023)

Pausing, renaming, removing and the disk kept free are the owner's, from the web app's Hosting tab or the API; an operator doesn't need to do them.

**Pause** (`POST /v1/hosts/{id}/pause`, `.../resume`):
- A paused host gets no new offers, and a session it's running finishes. It's still online and still counts as active.
- `until` is optional and must be within 7 days; a pause with an end ends by itself, with nothing to run. One with no end lasts until the owner resumes.
- If a host isn't being offered work and its owner doesn't know why, check `paused` and `pausedUntil` in `GET /v1/hosts/{id}`, then its free disk (below).

**Keep free on my disk** (`keepFreeGb` in the listing, 10 to 500, default 20): a host is offered a session only when its free disk less this covers the session's files and scratch space. A host that reports 25 GB free with the default is offered sessions needing up to 5 GB. A host that never reports its free disk gets none.

**Remove** (`DELETE /v1/hosts/{id}`):
- Refused with 409 `host-busy` while the host has a session that hasn't ended: pause it and try again after the session.
- Otherwise it revokes the host's certificates and enrolment code, closes its agent's stream, and drops it from its owner's lists. The agent can't come back with its old certificate; the owner adds the machine again and enrols with a new code.
- The row stays, because the ledger points at it. `hosts.status_changes` has a row for it, "removed by its owner". The operator command `activate-host` refuses a removed host.
- Its earnings stay in its owner's total.

**Run self-test** (`POST /v1/hosts/{id}/self-tests`, the machine page's button; an admin's is `POST /admin/v1/hosts/{id}/self-tests` with a reason, audited as `host.run_self_test`, on the host's page in the console): the host's app runs its full self-test now and each check shows on the page as it ends (`GET .../self-test`, read every 2 seconds). It is refused, and the page says why, with 409 `host-offline` (the app isn't connected), 409 `host-busy` (a session is running), 409 `self-test-running` (one is going; a run the app never answers stops counting after 10 minutes) or 429 `self-test-limit` (6 in 24 hours). The result is also the host's latest self-test and one more in its record for the host score. While a requested run is going the app declines renter offers (`self_test_running`, an additive `OfferDeclineReason`), and the scheduler moves on to another host; it takes work again when the report is sent.

**Reliability** (ADR 0041): the machine page says `Reliability: Good`, `Fair` or `New` and what lowers it; the host's page in the console has the numbers (`score` in `GET /admin/v1/hosts/{id}`): reliability and bandwidth from 0 to 1, the session and self-test scores they are made of, what was taken off for upheld reports and flags, and when they were worked out. They are worked out nightly and after each of the host's sessions ends or is lost. A host with nothing recorded counts as 0.5 on both. If a host is never offered work and its score is the reason, price is the first thing to compare: the score only breaks ties of price, and moves a host by at most about the weight of reliability (0.35 of 1) against price (0.3).

**The suggested price** (`GET /v1/hosts/{id}/price-band`): the range among other active hosts with the same GPU model, leaving out the top and bottom 10%. With fewer than 3 such hosts it falls back to `scheduling.price-band-defaults` in `application.yaml`, by the GPU's memory class, in paise a minute (1 paisa a minute is ₹0.60 an hour):

| GPU memory class | Low | High | An hour |
| --- | --- | --- | --- |
| 4 GB | 4 | 7 | ₹2.40 to ₹4.20 |
| 6 GB | 6 | 11 | ₹3.60 to ₹6.60 |
| 8 GB | 8 | 14 | ₹4.80 to ₹8.40 |
| 12 GB | 12 | 20 | ₹7.20 to ₹12.00 |
| 16 GB | 16 | 28 | ₹9.60 to ₹16.80 |
| 24 GB | 24 | 42 | ₹14.40 to ₹25.20 |

These are starting guesses. Change them in `application.yaml` (no code change), and the 4, 6 and 8 GB ones in `docs/site/host-guide.md` too, once real listings show what hosts charge; a change needs a deploy.

**Telemetry** (`GET /v1/hosts/{id}/telemetry`): the latest GPU readings and the last hour, a point a minute, kept in Valkey (`agentgateway:telemetry:{host id}`, a list of 60, gone an hour after the last heartbeat). It feeds the owner's screen only. If Valkey is down the screen shows no history; nothing else is affected.

**Earnings** (`GET /v1/earnings`, `GET /v1/hosts/{id}/earnings`): read from the ledger's `host_payable` entries. To check a figure, sum them:

```sql
select owner_id as host_id,
       sum(case direction when 'credit' then amount_paise else -amount_paise end) as earned_paise
from billing.ledger_entries
where account = 'host_payable'
group by owner_id;
```

The owner-wide total is the sum of this over the hosts the person owns, removed ones too. Payouts move it on to the owner's UPI ID weekly (ADR 0040, docs/runbooks/payouts.md); the earnings figures count only what sessions caused.
