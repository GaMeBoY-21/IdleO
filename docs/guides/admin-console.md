# The admin console

How to run IdleO from the admin console: what each screen is for, who may use it, and the routines that keep the platform healthy. The decisions behind it are ADR 0027, 0051, 0053, 0056 and 0057; the operator commands (granting an admin, lockouts) are in [the console's runbook](../runbooks/admin.md).

## What it is and how you get in

The console is its own site: `https://admin.idleo.in/admin/` (locally `http://localhost:3004/admin/`). Its API answers no other site. If you aren't an admin, you see the same "We can't find that page" as any wrong address.

Getting in takes two steps:

1. **Sign in** with Google, or the link we email you. It's the same account as the renter app. Phone codes never sign in here.
2. **Prove it's you.** Use a **passkey** (your fingerprint, face or device PIN) or, as a fallback, the 6-digit code from your **authenticator app** or one of your ten **recovery codes**.
   - Your first visit always sets up the authenticator and shows the recovery codes once.
   - Add a passkey afterwards, under **Your access**, on each device you use.

How long a session lasts:

- It ends after 30 minutes without an action, and after 8 hours in any case.
- It lives only in that tab.
- **Leave the console** ends it at once.
- A sign-in from a new browser or address emails you.

**Step-up.** Some actions need a passkey or code given in the last 5 minutes: revealing personal data, every money action, role changes, exports, lifting a ban or a suspension, and unblocking an image. The console asks for it in place, then carries on with the same request.

**Lockout.** Five wrong codes or passkey attempts in 15 minutes lock admin access. Only an operator can undo it ([admin.md, "Locked out"](../runbooks/admin.md#locked-out)).

## Roles and what they may do

An Owner gives roles under **Your access**, and another admin approves each grant. An admin with no role can sign in and see only **Your access**. The full matrix, endpoint by endpoint, is `control-plane/src/test/resources/admin-permission-matrix.csv`, and the server refuses to start if an `/admin/` endpoint doesn't declare its permission.

| Area | Owner | Operations | Support | Trust & Safety | Finance | Auditor |
|---|---|---|---|---|---|---|
| Control room, inbox, approvals list | all | all | all | all | all | read |
| Decide approvals | yes | yes | yes | yes | yes | no |
| Users: read | yes | yes | yes | yes | yes | yes |
| Users: suspend | yes | yes | no | yes | no | no |
| Users: unsuspend (gated) | yes | no | no | yes | no | no |
| Reveal personal data | yes | no | yes | yes | yes | no |
| Hosts: activate, self-test | yes | yes | no | no | no | no |
| Hosts: suspend, revoke certificates | yes | yes | no | yes | no | no |
| Fleet and rollouts | yes | yes | read | no | no | read |
| Sessions: read | yes | yes | yes | yes | no | yes |
| Sessions: stop | yes | yes | no | yes | no | no |
| Session logs | yes | no | no | yes | no | no |
| Review queue: charge | yes | no | no | no | yes | no |
| Review queue: waive | yes | yes | no | no | yes | no |
| Reports (disputes): decide | yes | no | yes | yes | no | no |
| Reports: refund | yes | no | no | no | yes | no |
| Abuse, appeals, enforcement | yes | read | read | yes | no | read |
| Message reports: read a reported conversation, act on it | yes | no | no | yes | no | no |
| Images: block | yes | yes | no | yes | no | no |
| Images: unblock (gated) | yes | no | no | yes | no | no |
| Tickets: reply | yes | no | yes | no | no | no |
| Macros | yes | no | yes | no | no | no |
| Bulk actions | yes | yes | yes | yes | no | no |
| Money, ledger, payments, refunds, payouts | yes | no | some | no | yes | read |
| Payouts: run and release | yes | no | no | no | yes | no |
| Month close | yes | no | no | no | no | no |
| Tax files | yes | no | no | no | yes | no |
| Sanctions: decide | yes | no | no | yes | no | no |
| Countries: change | yes | no | no | no | no | no |
| Flags: change | yes | yes | no | yes | yes | no |
| Notices and broadcasts | yes | yes | no | no | no | no |
| Invites: create | yes | yes | no | no | no | no |
| Audit log | yes | no | no | no | no | yes |
| Manage admins, targets, tags | yes | no | no | no | no | no |

"Some" for Support means payments, refunds and invoices to read, for answering people; never the ledger or payouts. The Auditor reads and never writes: every write is refused.

## How every screen works

The same layout on every list:

- **Title row:** the screen's name, a "?" with what it's for, how many rows are loaded (`50+` while there are more), and the main action on the right.
- **Filter bar:** search first, then filters. Each active filter shows as a chip; press one to remove it. The tag, saved views and **Export CSV** sit quietly at the end of the row.
- **Table:** dense rows you can sort, with status pills and relative times (hover for the exact time). Personal data is masked. A row's own actions show as you hover over it.
- **Detail panel:** on a laptop or bigger (1200 px and up), pressing a row opens its record in a panel beside the list. The panel has the key facts, the timeline, the actions, and any approval an action needs.
  - **Esc** closes it.
  - **Open its own page** gives the record a full page.
  - A record's address opened directly always gets the full page.
  - On a phone, a row always opens the full page.

Every action works the same way:

1. It opens a sheet that says what will change and asks why. The reason goes to the audit log with your name.
2. If the record changed since you opened it, nothing is done: check it and confirm again.
3. A gated action becomes a request on **Approvals** instead of running now.

## The screens, in sidebar order

### Today

**Control room** (`g c`)
- **Purpose:** the platform at a glance.
- **What you see:** health, hosts online, sessions running, money figures, the settlement backlog, the latest reconciliation, what bookings missed (the demand and supply heatmaps by hour), and the funnel by sign-up week. Every figure opens the list behind it.
- **When:** first thing every day. A red backlog or mismatch needs a look ([alerts.md](../runbooks/alerts.md)).

**Inbox** (`g i`)
- **Purpose:** every piece of waiting work, in one list. See "The inbox and work queues" below.

**Approvals** (`g a`)
- **Purpose:** requests waiting for a second admin.
- **What you see:** each request with what it will change, who asked and why.
- **Actions:** **Approve** or **Reject**, with a reason. An export you asked for is fetched here, once.
- **When:** daily. See "Approvals" below.

### People and hosts

**Users** (`g u`)
- **What you see:** search by email, name, `@username` (one they hold or held) or id. Each record shows the account, its username and every name it has held, sign-ins, API keys, invite, credit grants, linked accounts (signals only) and notes.
- **Actions:**
  - **Suspend** (immediate, never gated).
  - **Reinstate** (gated).
  - **Grant credit**: at most ₹5,000 a grant and ₹20,000 in a wallet; gated.
  - **Reverse a grant** (gated).
  - **Reveal** one masked value, with a reason; it's logged and the person sees it in their export.
  - **Sign out everywhere**.
  - **Make them choose a new name** (Trust & Safety, `usernames.reset`): for an abusive or impersonating username, with a reason. The name is retired for good, the person is told, and nothing else opens for them until they choose again.
- **Runbook:** [usernames.md](../runbooks/usernames.md).

**Hosts** (`g h`)
- **What you see:** listing, agent, GPUs, certificates, score, status history and live telemetry.
- **Actions:**
  - **Activate**: refused without a valid certificate, a listing and a reported GPU.
  - **Suspend**.
  - **Revoke certificates**: the agent is cut off and the owner enrols it again.
  - **Run a self-test**.
- **Runbook:** [hosts.md](../runbooks/hosts.md).

**Fleet**
- **What you see:** hosts online, agent versions, reconnects, and agent rollouts.
- **Actions:** widen or pause a rollout; email the hosts on an old version.
- **Runbook:** [rolling-out-an-agent-release.md](../runbooks/rolling-out-an-agent-release.md).

**Invites**
- **What you see:** every invite code with its note and who used it. The code itself is never shown again.
- **Actions:** **Make invite codes** (1 to 200; more than 20 is gated). The new codes are shown once.
- **Runbook:** [invites.md](../runbooks/invites.md).

**Number checks**
- **Purpose:** an account unused for 90 days that a phone sign-in reached, with no verified email. Carriers recycle numbers, so the new holder may not be the owner. Top-ups, payouts and changes to the ways in wait until you decide.
- **Actions:**
  - **It's theirs:** everything carries on.
  - **Refuse the number:** its sign-ins end, keys made since the check are revoked, and that number can't sign in again.
- **Runbook:** [number-checks.md](../runbooks/number-checks.md).

### Sessions

**Sessions** (`g s`)
- **What you see:** search by session, renter, host or state. Each record shows the price, the spending cap, the charge, the timeline and each attempt. Never its inputs.
- **Actions:** **Force stop**. It's immediate, without a checkpoint; the renter is charged for the minutes it ran.

**Review queue**
- **What you see:** minutes only one witness saw (the agent or the lease), oldest first.
- **Actions:** **Charge** (refused past the cap or the renter's credit) or **Waive**. Each minute is decided once.

**Images**
- **What you see:** renters' own images the scanner refused or held.
- **Actions:** **Block** (immediate) or **Unblock** (gated, 24 hours alone).
- **Runbook:** [image-refused.md](../runbooks/image-refused.md).

### Trust and safety

**Reports**
- **What you see:** renters' reports, oldest first; answer each within 2 days. Each shows the session's minutes as both witnesses saw them and who kept what.
- **Actions:** **Refund** (out of our commission first, then the host's share; gated above ₹2,000) or **No refund**. The renter reads your reason.

**Chargebacks**
- **What you see:** disputes from Razorpay, each with its evidence deadline.
- **Actions:** submit the evidence in Razorpay's dashboard before the deadline. A lost dispute takes the frozen credit and suspends the account for review.
- **Runbook:** [breaching-chargeback.md](../runbooks/breaching-chargeback.md).

**Abuse**
- **What you see:** sessions the runner flagged (for example mining patterns), with the last hour's figures.
- **Actions:** **Ban**, **Clear** (gated, with a refund), and add a build to the signed blocklist. The figures only prompt a look; they never stop anyone.
- **Runbook:** [abuse.md](../runbooks/abuse.md).

**Appeals**
- **What you see:** the enforcement ladder (warn, limit, suspend, ban) and the appeals against it.
- **Runbook:** [handling-an-appeal.md](../runbooks/handling-an-appeal.md).

**Message reports**
- **What you see:** reports of conversations between renters and hosts (ADR 0078), oldest open first; each is due within a day. A report's page shows who reported whom and why, never the conversation until you ask for it with a reason. Every reading goes in both people's access log with your name and reason.
- **Actions:** **Hide** a message, **Warn** (the ladder's messages warning), **Restrict** their messages for 1 to 90 days (and **Lift** it early), or **Resolve** as no action, hidden, or suspended after using the ladder on their page. One report at a time; nothing here is bulk.
- **Runbook:** [message-reports.md](../runbooks/message-reports.md).

**Sanctions**
- **What you see:** payees whose names matched the OFAC, UN or EU lists in the daily check. A match holds their payouts; it never bans.
- **Actions:** **Someone else** (payouts go on) or **It's them**.
- **Runbook:** [sanctions.md](../runbooks/sanctions.md).

**Tickets**
- **What you see:** the threads behind the inbox's tickets, grievances and data requests.
- **Actions:** reply, apply a macro, send the person their data export (one a day).

### Money

**Money** (`g m`)
- **What you see:** the ledger's reconciliation runs (nightly, and any run from here) and their mismatches.
- **Actions:** **Run the check now**. It's read-only and moves no money.

**Payments**
- **What you see:** top-ups, and the nightly comparison with Razorpay (03:15 IST).
- **Actions:** run a day again, or accept a known difference.

**Refunds**
- **What you see:** renters asking for their unused bought credit back.
- **Actions:** **Approve** (gated above ₹2,000) or **Decline**. Money goes back only to the payments it came from.

**Invoices**
- **What you see:** tax invoices and credit notes.
- **Actions:** **Credit note** (gated): it takes part of a document back, with its tax in the same proportions.

**Payouts**
- **What you see:** the weekly batch preview, the payout history, and the nightly comparison with RazorpayX (03:45 IST).
- **Actions:** **Run the batch**, **Release** (always gated), **Pay one host now**.
- **Runbook:** [payouts.md](../runbooks/payouts.md).

**Verification**
- **What you see:** hosts' PANs and UPI IDs waiting for a check.
- **Actions:** **Verify** or **Reject**.

**Clawbacks**
- **What you see:** refunds taken back from a host after their payout.
- **Actions:** **Waive** (gated).

### Books

**Ledger**
- **What you see:** accounts, entries, transactions and the trial balance. Read-only; an imbalance pages.

**Adjustments**
- **What you see:** manual ledger corrections.
- **Actions:** **Reverse** (gated).

**Months**
- **What you see:** each month's close checklist.
- **Actions:** **Close** or **Reopen**, both approved by another admin.
- **Runbooks:** [month-close.md](../runbooks/month-close.md), [reopening-a-period.md](../runbooks/reopening-a-period.md).

**Settlements**
- **What you see:** Razorpay's and Stripe's daily settlements, matched with the ledger.
- **Actions:** **Fetch a day**, or resolve a difference.
- **Runbook:** [settlement-mismatch.md](../runbooks/settlement-mismatch.md).

**Money reports**
- **What you see:** monthly figures for the books.

**Tax**
- **What you see:** the CA's monthly pack and the TDS file.
- **Actions:** ask for either. Both are gated, because they hold whole PANs.
- **Runbook:** [sending-the-ca-pack.md](../runbooks/sending-the-ca-pack.md).

### Platform

**Countries**
- **What you see:** which countries are open.
- **Actions:** **Ask to open it** (another admin approves) or **Close it now** (immediate; what's running finishes). A sanctioned country never opens.
- **Runbook:** [markets.md](../runbooks/markets.md).

**Flags**
- **What you see:** the kill switches and maintenance mode. See below.

**Notices**
- **What you see:** breach notices to named people, and scheduled broadcasts.
- **Actions:** send a notice or schedule a broadcast (gated over 20 people).
- **Runbook:** [breach.md](../runbooks/breach.md).

**Audit log**
- **What you see:** every privileged action, and the access log of reveals and downloads. Nothing can change a row.
- **Actions:** **Verify the chain**.
- **Runbooks:** [audit-log.md](../runbooks/audit-log.md), [audit-chain.md](../runbooks/audit-chain.md).

### Settings

**Your access**
- **What you see:** your roles, passkeys, authenticator and sessions. For an Owner it also shows every admin, their roles, everyone's sessions, and the tags and queue targets.

## The inbox and work queues

The inbox gathers every kind of waiting work into one list, sorted by priority and then by what's due soonest. Each module offers its own queue, and the inbox shows only the kinds your role may read.

| Kind | Target |
|---|---|
| Grievance | first reply in 24 h, resolved in 15 days (IT Rules) |
| Ticket | first reply in 24 h |
| Chargeback | Razorpay's evidence deadline (a breach pages) |
| Abuse, running session | 15 minutes |
| Abuse | 24 h |
| Report | 24 h |
| Data request | 30 days (DPDP Rules) |
| Verification | 48 h |
| Review minute | 24 h |
| Approval | before it lapses (72 h) |
| Appeal | 7 days |

How the inbox works:

- **Claiming:**
  - **Claim** with `e`. If two admins claim at once, one wins and the other is told who has it.
  - A claim with no action for 30 minutes is released by itself.
  - Reassigning needs `queues.assign`.
- **Priority** comes from age against the target, money at stake, whether a running session is affected, and the `vip` and `fraud-suspect` tags. It can be overridden, with a reason.
- **Macros** (`m`): a saved reply with variables, plus any state, tag or priority changes, applied in one step ([writing-a-macro.md](../runbooks/writing-a-macro.md)).
- **Bulk actions:**
  - Select rows with `x`, or a range with `Shift-x`. A bulk action can assign, tag, set priority, close tickets, apply a macro, or warn.
  - You type back the number of items. More than 20 needs approval.
  - Assigning, tagging, priority and closing can be undone for 10 minutes.
  - **Money and enforcement beyond a warning are never bulk actions.** They aren't on the menu at all.

## Approvals

Some actions need a second admin who holds the same permission. They become a request on **Approvals**:

| What | When | Wait if you're the only one |
|---|---|---|
| Refunds, report refunds | above ₹2,000 | 1 hour |
| Credit grants and reversals, clawback waivers, credit notes | always | 1 hour |
| Payout release | always | 1 hour |
| Role grants and removals | always | 24 hours |
| Unsuspending, clearing abuse, reactivating a host | always | 24 hours |
| Unblocking an image | always | 24 hours |
| Invites and notices | over 20 | 1 hour |
| Tax files (TDS, CA pack) | always | 1 hour |
| Exports with personal data | always | 1 hour |

Rules:

- **Nobody approves their own request.** If the record changed after the request was made, approving it is refused and nothing happens.
- Requests expire after 72 hours.
- **Solo mode:** when nobody else holds the permission, the request waits the delay above instead. Every Owner is emailed, and anyone who may decide it can **Cancel** it. When a second admin joins, the request waits for them.
- **Stopping something is never gated:** suspending, holding a payout, blocking an image, stopping a session, pausing a flag.

**Appeals.** The admin who enforced a step can't decide its appeal while another eligible admin can. A second pair of eyes is the point of an appeal. When nobody else can, the decision is marked `same_reviewer` in the audit log. A reversal goes through the same approved lift.

## Kill switches and maintenance mode

**Flags** holds one switch per risky flow. **Pause** takes effect at once, with a reason and an optional end. **Run again** needs another admin; with nobody else, it runs at once. The server enforces every switch, so a paused flow is refused even if someone calls the API directly.

| Switch | Stops | Owner |
|---|---|---|
| `bookings.new` | new bookings | Operations |
| `sessions.start` | sessions starting on hosts (booked ones wait) | Operations |
| `payouts.send` | sending payouts to RazorpayX | Finance |
| `topups` | new top-ups (a payment already made is still credited) | Finance |
| `signups` | new accounts | Operations |
| `hosts.link` | linking new laptops | Operations |
| `images.custom` | renters' own images | Trust & Safety |
| `ratings` | new ratings, their tags, "Not now" and the reminder email | Trust & Safety |
| `maintenance` | every write in the app (it goes read-only) | Operations |

**No switch stops a running session.** Running sessions carry on, and their minutes are metered and billed as usual. To stop one, use **Sessions, Force stop**.

**Maintenance mode** makes the app read-only and shows a banner with the expected end. These keep working:

- the console;
- payment webhooks;
- agents;
- running sessions and metering;
- signing in;
- a renter stopping their session.

Runbooks: [stop-the-bleeding.md](../runbooks/stop-the-bleeding.md), [maintenance-mode.md](../runbooks/maintenance-mode.md).

## Routines

**Daily**
- **Control room:** health, money, the backlog, and what bookings missed.
- **Inbox:** anything breaching or about to, then your claims. Chargebacks first: they page.
- **Approvals:** decide what's waiting.
- **Money and Settlements:** last night's mismatches ([settlement-mismatch.md](../runbooks/settlement-mismatch.md)).
- **Reports:** nothing older than 2 days.
- **Images** and **Abuse:** what the scanner and the runner flagged.

**Weekly**
- **Payouts:** check the Monday batch's preview, then release it. Clear **Verification** before the run.
- **Fleet:** widen a healthy rollout.
- **Audit log:** verify the chain, and read the access log for reveals and exports.
- **Your access:** who's an admin, and whose sessions are open.
- **Inbox macros:** retire stale ones, and write the replies you keep typing.
- **Control room funnels:** each sign-up week's conversion.

**Monthly**
- **Months:** clear the checklist, then close the month ([month-close.md](../runbooks/month-close.md)).
- **Tax:** ask for the CA's pack and send it through the secure channel, never by email ([sending-the-ca-pack.md](../runbooks/sending-the-ca-pack.md)).
- **Ledger:** check the trial balance against the closed month.

The [admin handbook](../runbooks/admin-handbook.md) splits these routines by role.

## Keyboard shortcuts and the command menu

None of these fire while you're typing or while a sheet is open. Press `?` on any screen to see its keys and its runbook.

| Keys | Does |
|---|---|
| `Ctrl K` / `⌘ K` | Command menu: find any person, host, session, payment, ticket or image, or go to a screen |
| `/` | Search the list you're on |
| `?` | This screen's keys |
| `g` then `c`, `i`, `a`, `u`, `h`, `s`, `m` | Go to Control room, Inbox, Approvals, Users, Hosts, Sessions, Money |
| `j`, `k` | Next, previous row |
| `Enter`, `r` | Open the row (beside the list on a laptop) |
| `Esc` | Close the panel or the sheet |
| `x`, `Shift-x` | Select a row, or a range, on a list with bulk actions |
| `e` | Inbox: claim the row |
| `m` | Inbox: apply a macro |

What the command menu finds:

- a whole id, email, UPI ID or PAN;
- part of a name;
- a Razorpay id, a document or ticket number, or an image digest.

Part of an email, UPI ID or PAN finds nothing, on purpose. Every search goes into the access log with its text masked. More than 120 searches a minute are refused.
