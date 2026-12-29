# 0098. Carry what rounding leaves of a laptop's share

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

A renter's charge for a session is rounded up to the minor unit, and the host's share of each settlement is rounded down
to it (ADR 0017); the platform keeps the rest. The fraction was carried only within one session, so every short job lost
it. A one-minute job at ₹2.40 an hour charges 4 paise: 3.2 are due to the host and 3 were paid. With prices that move
₹0.60 at a time the most lost is 0.8 paise a job, and at any price under 1 paisa; a laptop running one-minute jobs for a
30-day month is 43,200 jobs, so about ₹346, or ₹426. That is more than the ₹1 a month we are willing to round away.

## Decision

The fraction is carried for each laptop and currency, from settlement to settlement, in `billing.host_remainders`, in
six-thousandths of a minor unit (a sixtieth of a minute's price times a percent of commission), and every change is kept
against the ledger transaction that made it (`billing.host_remainder_changes`), so a repeat changes nothing.

Who gets the odd paisa:

| What | Rounded | When |
| --- | --- | --- |
| The renter's charge | up, over the session so far | at each settlement |
| The host's share | down, with what's carried for the laptop added first | at each settlement |
| Our commission | the charge less the host's share | at each settlement |
| A waiver's give-back | the host's part down, its carried fraction taken back with it | when waived |
| A report's refund | from our commission first, then the hosts in proportion; leftover paise to those rounding cut most | when resolved |
| TDS | to the nearest paisa, half up | at payout |

A host is never owed a whole minor unit that hasn't been paid. A share is never more than the renter was charged for
those minutes, so a transaction's parts always add up to the charge.

## Alternatives considered

- **Keep the rule and say so in the Host guide:** the loss can pass ₹1 a month by two orders of magnitude.
- **Round the host's share to the nearest paisa:** it moves who loses, not that someone does, and a charge could owe a
  host more than it took.
- **Keep sub-paise amounts in the ledger:** money is whole minor units everywhere (ADR 0066).

## Consequences

A laptop's next job may be paid a paisa more than its own 80%. The carried fraction, under 1 paisa, is not money in the
ledger until it makes a whole minor unit; a laptop removed with one never runs the job that would pay it.
