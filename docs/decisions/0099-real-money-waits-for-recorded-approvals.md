# 0099. Real money waits for recorded approvals

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

Live keys were already refused in places: `ProductionSettingsGuard` refuses test keys in production and live keys
elsewhere, live RazorpayX keys while `legal.tds.confirmed` is false, and a draft legal text for an open country; opening a
country takes two admins (ADR 0066); the pilot starts top-ups and payouts paused (ADR 0070). Nothing recorded that
Razorpay, the accountant or the lawyer had approved anything.

## Decision

With live keys, no payment is started and no payout is sent until the console holds each approval it needs, with its
document, the date on it and who gave it (Countries, Real money; `billing.live_money_approvals`, append-only).

- Taking money: Razorpay's approval to collect, the chartered accountant's opinion, the lawyer's.
- Paying hosts: Razorpay's approval to pay through RazorpayX, the accountant's, the lawyer's.

Recording or withdrawing one takes `markets.change`, and a reason, and is audited. The check is where the money would
move, on the server (`billing.LiveMoney`), and test keys are never asked, so nothing changes until live keys exist. A
payout made while approvals are missing waits, as one made while payouts are paused does. A renter's top-up is refused.

## Alternatives considered

- **A setting in the deployment:** it says nothing of who approved what, and a commit could turn it on.
- **Two admins for each record:** one admin with the permission that opens a country records it; opening the country
  still takes two, and there is one person running this today.

## Consequences

Going live needs the records typed in first (docs/runbooks/going-live-payments.md). Withdrawing an approval stops new
money at once; money already on its way finishes.
