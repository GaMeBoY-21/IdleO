# 0100. The profit page: what we count and what we assume

- **Status:** Accepted
- **Date:** 2026-12-30

## Context

The ledger says what renters paid and what hosts earned, not what a session cost: storage, email, payment fees, outside
checks, and the server and tools that no session pays.

## Decision

A console page (Money, Unit economics), read from the standby, for a period: by GPU model, laptop, service and in all.

- **Income** is bought credit a session drew, before GST. Free credit used is shown and never counted as income.
- **A session's costs:** the hosts' share, its files (byte-days and writes), its emails, the payment fee on the bought
  credit, and the GST we owe on what free credit paid for.
- **Costs no session pays** (payouts, UPI and PAN checks, other emails) come off the period's total.
- **Counts are metered** by the module that owns them (`billing.CostMeter`), never by reading another's tables.
- **Prices are assumed**, typed by an admin with a note, append-only, shown with who set them and when. The payment fee
  uses the rate Razorpay actually kept once settlements are matched.
- **Fixed costs** are typed in monthly; the page divides them by what a GPU-hour left in the period.

The prices the release began with, read on 30 December 2026 at ₹92.50 to the dollar:

| Price | Assumed | From |
| --- | --- | --- |
| A GB stored a month | $0.015 | https://developers.cloudflare.com/r2/pricing/ |
| A million writes | $4.50 | the same |
| 1,000 emails | $0.40 | https://resend.com/pricing ($20 for 50,000) |
| A payment | 2%, and 18% GST on the fee | https://razorpay.com/pricing/ |
| A payout | ₹5 and GST, **a guess** | RazorpayX publishes no fee a payout |
| A UPI ID check | ₹3 and GST, **a guess** | RazorpayX publishes no validation fee |
| A PAN check | nothing | checked by hand |

RazorpayX's monthly plan (https://razorpay.com/x/pricing/) is a fixed cost to add once payouts are live.

## Alternatives considered

- **Booking every cost in the ledger:** most have no invoice a session can be tied to; a list price assumed and marked
  says more than a ledger of guesses.
- **A spreadsheet:** it goes stale, and can't count files or emails.

## Consequences

The figures are as good as the typed prices: check them against each month's invoices. A price changed applies to past
periods too.
