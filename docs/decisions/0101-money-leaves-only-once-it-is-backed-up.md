# 0101. Money leaves only once the decision to send it is in the backups

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

The database's log is archived as each segment fills, at least every 30 seconds (ADR 0047), so losing the server loses up to that much. A payout was sent to RazorpayX as soon as its row was committed. A server lost in between would be restored without the row, the host's earnings would be back in `host_payable`, and the next run would pay them again under a new payout id, which is a new idempotency key: RazorpayX would not know it was the same money. Refund parts had the same gap, through an admin approving again.

## Decision

`payouts.payouts` and `billing.refund_parts` keep where in the write-ahead log each row was made (`made_at_lsn`, filled by the column's default). The kernel's `BackedUp` says whether a later segment than that one has been archived (`pg_stat_archiver`); the two senders skip a row until it has, and their scheduled resend picks it up. Where the database archives nothing (tests, the end-to-end stack) nothing waits.

## Alternatives considered

- **Synchronous replication to another region:** closes the gap for every row, but needs a second server and adds its round trip to every commit. A question for before real payments (service-levels.md).
- **Asking the provider what it has before each run:** it can't be asked by host and amount reliably, and Stripe and RazorpayX differ.
- **A fixed delay before sending:** a delay says nothing when archiving is failing, which is when it matters.
- **Switching the log at once (`pg_switch_wal`):** shorter waits, but needs a privilege the application role doesn't have.

## Consequences

A payout or refund goes out up to a minute or so later. While archiving fails, none goes out (DatabaseArchivingFailing already alerts). The gap stays for money coming in (top-ups), which the nightly reconciliation with the provider finds, and for a deliberate rewind to before a payout was made (backups.md, "What a restore undoes").
