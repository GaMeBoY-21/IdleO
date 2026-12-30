# 0105. Support email goes through an outbox, and sending has a daily budget

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

A ticket was saved and its emails were then sent from Spring Modulith's event publications (ADR 0037), retried eight times and given up on without a word. Nothing stored whether an answer had left, so a ticket showed "resolved" whose answer never did, and a bounce was noted against the address but not against the answer. A form sent twice made two tickets. The "we've got it" email went to whatever address was typed, with no limit per address, out of Resend's 100 a day (ADR 0036) that sign-in codes and money notices also come from.

## Decision

**The outbox.** `support.emails` holds one row for each email a ticket owes, written in the transaction that saves the message or the answer (CLAUDE.md rule 3). It's sent once that commits, and a job picks up whatever is still due. A refusal is tried again after 1, 2, 4 and so on minutes, at most an hour apart, and given up on after ten tries. Its `Message-ID` is the row's id, and so is Resend's idempotency key.

**What "sent" means.** The mail provider took the email. That it reached anyone is something only a bounce can contradict: a hard bounce on the webhook marks the message it was about. An answer that is given up on or bounces puts its ticket back to open, and the console shows why beside it, with **Send again** (a new row and a new `Message-ID`).

**A crash between the provider taking it and our saving that sends it again.** A process that died just before the provider took it looks exactly the same. After five minutes the claim lapses and it's sent under the same `Message-ID` and idempotency key, which Resend keeps for a day. At worst a person reads an answer twice; the other way round, an answer would be lost and shown as sent.

**The day's budget.** Every email we send, support's or not, is counted by the UTC day (`notifications.email_days`, the one counter: a development stack's free-plan limit of ADR 0067 is held by it too, no longer by its sender) against `notifications.email.daily.limit` (100). What can be switched off or is only a courtesy stops earlier: ordinary notices and answers at 70, acknowledgements at 50. The rest is kept for sign-in codes, money, safety and the account, and for privacy and grievance answers. A held email goes the next day and isn't counted as a failed try.

**Acknowledgements.** At most one an hour to an address, and twenty a day to people who aren't signed in. The ticket is made either way, the answer says whether an email is coming, and the form says no more than that.

**Sending a form twice** makes one ticket: both forms send `Idempotency-Key` (ADR 0019). For someone not signed in the key belongs to the address they gave. A request without the header still works, for pages loaded before this.

## Alternatives considered

- **Keep the event publications and add a status column.** They retry a listener, not an email: nothing to show beside a message, no backoff of our own, nothing to send again, and a completed publication is deleted.
- **Send inside the request and report failure.** A slow mail server would hold the form, and a failure after the save would look like a failure to save.
- **Fall toward not sending** (mark it sent before handing it over). An answer lost to a crash would be shown as sent.
- **A paid plan instead of a budget.** It moves the limit and keeps the problem: a stranger could still use the day up.

## Consequences

The console says what happened to each email. A day with more than 100 emails delays the least important ones, visibly, and the control room shows today's count. The count is of emails handed over, not of what Resend counted: an email sent twice by the crash above counts twice here.
