# 0083. A little free credit at once, and invites that bring some

- **Status:** Accepted
- **Date:** 2026-12-26

## Context

Every free-credit grant waited for another admin's approval, or an hour with one admin (ADR 0051). That's right for ₹5,000 and wrong for the ₹100 that lets an invited friend run a first job: the pilot (ADR 0070) has one admin, and free credit is the only credit there is. Inviting someone was a code to copy, an address to explain, a code to type, and then a grant to wait for.

What must hold: no path gives credit twice, or more than the limits below; every rupee is one `Ledger.post`; and one admin's stolen session can't empty the promotions account.

## Decision

**A small grant runs at once.** Up to `billing.credits.at-once-paise` (₹1,000) a grant and `billing.credits.at-once-day-paise` (₹5,000) by one admin in any 24 hours. Beyond either, the grant is ADR 0051's approval, unchanged. Reversals, waivers, credit notes and refunds are as they were. The other limits stay: ₹5,000 a grant, ₹20,000 a wallet, a reason, the audit log.

- `CreditAllowance` decides, on the server, under a lock on the admin held until the grant commits, from `billing.credit_allowance_uses`. Two grants at once can't both take the room left for one.
- An account in another currency is counted in rupees at today's rate, rounded up. With no rate, it needs approval.
- What another admin approved doesn't count: the limit is on what one person does alone.
- Production refuses to start with either limit set higher (`ProductionSettingsGuard`): raising them is a reviewed change.
- `GET /admin/v1/credit-grants/allowance` tells the console what's left, so the sheet says "Added right away", or how long it waits and why, before anyone confirms. The server decides again when it's asked.

**An invite can bring credit.** Making one with an amount needs `money.adjust` as well as `invites.create`, and counts against the same limits when it's made: 0 to ₹1,000, for an invite that opens renting. Its room comes back when it's cancelled or lapses, and 24 hours after its credit is given.

- The credit is given as the code is used, through `CreditGrants`, with the invite's id as the idempotency key: once, whatever asks and however often.
- Over the limits, making the invite is refused with the reason. It isn't sent for approval: the code is shown once, to someone who's there to send it.
- If the credit can't be given, the friend still gets in. The invite shows **Credit owed**, the admin who made it is told, and one button gives it.
- Identity declares the port `InviteCredits` and billing implements it, so billing depends on identity and never the other way (ADR 0015).

**One link, with the code after the `#`.** `https://app.<domain>/join/#IDLE-XXXX-XXXX`, or the host site's for hosting alone. A browser never sends what's after a `#`, so no server, log or link preview sees the code. The page takes it out of the address bar at once and keeps it on that device for a day at most, through sign-in, the terms and the username, then uses it. A code that's refused is forgotten, and the code page says why. The admin sends the message themselves; it's shown once, like every code.

**The person gets one notice** in the bell for each grant: "₹100.00 of free credit was added."

## Alternatives considered

- **No approval for any grant.** One stolen session could then give ₹20,000 to every wallet it can find.
- **A shorter wait for small grants.** Any wait means coming back, and the friend is there now.
- **Counting an invite when it's used.** An admin could make a thousand ₹100 invites in a day, and the limit would then refuse friends who had been promised credit.
- **An invite over the limits waits for approval.** The code would have to be kept in the open until then, or shown to nobody.
- **The code in the path or the query.** Both reach access logs, analytics and the previews chat apps fetch.
- **The console sending the invite by email or WhatsApp.** We'd keep an address of someone who never came to us (ADR 0037).

## Consequences

- One admin can have ₹5,000 of invites waiting: fifty at ₹100. Cancelling the ones nobody will use makes room.
- One admin alone can give ₹5,000 a day, about ₹1.5 lakh of free credit in a month. Every grant is audited; look at Credit grants when the promotions account moves faster than expected.
- The link works in the browser it was opened in. Someone who opens the sign-in email in another browser opens the invite again there; the code page says so.
- While a release rolls out, the version before lets a friend in and doesn't know about their credit. That invite shows Credit owed.
