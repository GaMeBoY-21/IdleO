# Going live with payments

What Razorpay needs before it takes real money, and where we stand. **Nothing here is switched on.** Live keys go in at S5, once the server and the domain exist.

## What's missing today

| Razorpay asks for | Where we stand |
| --- | --- |
| Business KYC | **Not done** |
| A bank account | **Not done** |
| A live website on its own domain | **Waits for S5** |
| Terms, Privacy and Refunds pages | **The pages exist but say "Being drafted."** A lawyer's text has to go in first (`docs/site/legal/README.md`) |
| An About page | **There isn't one** |
| Contact and Pricing pages | Built |
| RazorpayX, for payouts | **Not activated:** x.razorpay.com answered "Access denied" on 2026-12-08 |

The lawyer's text and the KYC take longest, and neither needs the server: start them first.

## What Razorpay asks for

From Razorpay's documents, read 2026-12-08. Check them again on the day.

**KYC** ([documents by business type](https://razorpay.com/docs/payments/business-types-kyc-documents)):

| Business | Documents |
| --- | --- |
| Individual, not registered | PAN, and Aadhaar, passport or another address proof |
| Sole proprietorship | The owner's PAN and address proof, and two of: Udyam (MSME), GST certificate, Shop & Establishment, IEC, a postpaid mobile bill |
| LLP | Certificate of incorporation or LLP deed, the LLP's PAN, the signatory's PAN and address proof, a power of attorney, the beneficial owners |
| Private limited | Certificate of incorporation, MOA and AOA, the company's PAN, the signatory's PAN and address proof, a board resolution or power of attorney, everyone with more than 10% |

**A bank account:** its number and IFSC. Razorpay deposits ₹1 to check it ([set-up](https://razorpay.com/docs/payments/set-up/)).

**The website** ([business website details](https://razorpay.com/docs/payments/dashboard/account-settings/business-website-details/)). Razorpay gives no live API keys without it, and checks these pages automatically:

| Razorpay wants | Our page |
| --- | --- |
| About us | None yet. `/about/` redirects to the home page |
| Contact us | `https://idleo.in/contact/`: a form, and the grievance officer's name, email and postal address, from `LEGAL_GRIEVANCE_*` |
| Pricing | `https://idleo.in/pricing/` |
| Terms and conditions | `https://idleo.in/terms/` |
| Privacy policy | `https://idleo.in/privacy/` |
| Cancellation and refunds | `https://idleo.in/refunds/` |
| A sample invoice | One of our PDFs, from Credit's documents |
| A test account, if there's a sign-in | Make one for the reviewer, with an invite code |

**Payouts** (RazorpayX) are activated apart, with their own KYC and account. Live mode also needs the server's IP addresses on its [allowlist](https://razorpay.com/docs/x/dashboard/allowlist-ip/); test mode doesn't.

## At S5, in this order

1. The lawyer's texts are in force, the About page is up, and the site is live on `idleo.in`.
2. Finish Razorpay's KYC with the website's pages. Wait for **Live mode** to open.
3. The accountant has answered the LEGAL(confirm) tables in ADR 0039 and ADR 0040, and each approval below is recorded in the console ([The lock on real money](#the-lock-on-real-money)).
4. In **live** mode: generate new API keys, set payment capture to automatic, and add the webhook `https://api.idleo.in/v1/payments/razorpay/webhook` with a new secret and the events in [payments.md](payments.md). Test mode's keys don't work in live mode.
5. Put the values in production's secrets, `deploy/clusters/production`'s SOPS file `control-plane.yaml` ([secrets.md](secrets.md)), and nowhere else:
   - `RAZORPAY_KEY_ID` (`rzp_live_…`), `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET`;
   - `INVOICING_GSTIN`, `INVOICING_LEGAL_NAME`, `INVOICING_ADDRESS`.
6. Pay ₹1 of real money, see it credited once, and refund it.
7. The next morning, the 03:15 reconciliation finds nothing.

Then payouts:

1. Get RazorpayX activated for the account.
2. Put its test keys in `control-plane/.env` and run step 6 of the checklist, the payout that was skipped ([real-services.md](real-services.md#payouts)).
3. Go live as [payouts.md](payouts.md) says, "Going live".

## What stops a mistake

The control plane checks its settings before anything else (`ProductionSettingsGuard`; `LegalTexts` for the last of production's) and refuses to start:

- **in production**, with a test key, an API that isn't Razorpay's, no webhook secret, or no GSTIN, legal name or address for invoices;
- **in production**, with live RazorpayX keys before `LEGAL_TDS_CONFIRMED` is `true`;
- **in production**, while an open country's legal text still says "draft";
- **anywhere else**, with a live key. `./start.sh --real` refuses one too, before it starts anything.

## The lock on real money

Live keys move nothing until the console has each approval on record, with its document, the date on it and who gave it (Console, Countries, under Real money). With test keys nothing is asked.

| To | Needs on record |
| --- | --- |
| Take real money from renters | Razorpay's approval to collect, the chartered accountant's opinion, the lawyer's opinion |
| Pay hosts real money | Razorpay's approval to pay through RazorpayX, the chartered accountant's opinion, the lawyer's opinion |

## Questions to send

This section goes to Razorpay, the chartered accountant and the lawyer as it is. It names no person.

### How the money moves

1. A renter buys credit by card or UPI through Razorpay, which settles it to our bank account. Credit can be spent only on our platform. Unused bought credit can be refunded to the card or UPI it came from, and it never expires. We also give free credit, which has no cash value and expires after 90 days.
2. The renter spends credit by the minute on a laptop that belongs to another person, the host. In our books 80% of the price is then owed to that host and 20% is ours. Today our tax invoice to the renter is for the whole price, with 18% GST.
3. Seven days after a session, on a Monday, we pay the host by UPI from our RazorpayX balance, which we fund from our bank account, less tax deducted at source.

```
 RENTER                  RAZORPAY                  OUR BANK ACCOUNT
   |---- card or UPI ------->|------ settlement ------->|
   |                                                    |
   |   in our books, no money moves:                    | we move money across
   |   each minute used: 80% owed to the host           v
   |                     20% ours              OUR RAZORPAYX BALANCE
                                                        |
 HOST <------ UPI, weekly, after 7 days, less TDS ------|
```

### What we read in public, on 30 December 2026 (please correct us)

- [Razorpay Route's FAQ](https://razorpay.com/docs/payments/route/faqs/) (undated): Route needs domestic turnover over ₹40 lakh, or export turnover over ₹5 lakh, in FY 2025-26 or FY 2024-25; accounts that didn't show it lost Route from 1 January 2026; a linked account must be the one that deals with the customer. For a business without Route it describes two steps: payments settle to your account, and you transfer to vendors yourself.
- [RazorpayX payouts](https://razorpay.com/docs/x/payouts/) (undated): no limit on who may be paid is stated, after activation and KYC.
- [RBI's Payment Aggregator Directions](https://rbi.org.in/Scripts/BS_ViewMasDirections.aspx?Id=12896), 15 September 2025, updated 11 November 2026: a payment aggregator collects customers' payments for merchants and settles them on; it needs the RBI's authorisation (₹15 crore net worth when applying) and keeps merchants' money in escrow.
- [RBI's Prepaid Payment Instrument Directions](https://rbi.org.in/Scripts/BS_ViewMasDirections.aspx?id=12156), 27 August 2021, updated 30 September 2026, paragraph 2.1: a closed system instrument buys only from its issuer, can't pay for another's services and needs no authorisation. The page also says this three-way classification has since been modified; we couldn't confirm what replaced it.

### For Razorpay

- **R1.** May we collect from renters and pay hosts through RazorpayX from our own account, as above? Or does it need Route, and so its turnover minimum, or another product or approval?
- **R2.** What must a renter be shown about the host, and a host about the renter, at checkout, on receipts and on statements? Today a renter sees the laptop's model and price, not its owner; a host never sees who rented; after a session the two can message each other by username.
- **R3.** Who does KYC on hosts, and what must it cover? Today we check the PAN with the name on it, and that the UPI ID's registered name matches.
- **R4.** Who bears a chargeback on credit that has been spent and paid on to a host? May we take it from the host's later earnings? What evidence do you need?
- **R5.** How long does RazorpayX remember a payout's idempotency key? What does a payout cost, and a UPI ID validation?

### For the lawyer

- **L1.** Is bought credit a prepaid payment instrument? It is spent only on our platform, but on laptops other people own, who receive 80% of it.
- **L2.** Does the answer change if credit can be refunded, expires, or pays a third person?
- **L3.** Does collecting and paying on this way make us a payment aggregator, or does Razorpay's authorisation cover it?
- **L4.** Which duties does a marketplace like ours have, to renters and to hosts: what must be shown about sellers, grievance handling, what the terms must say, what records to keep?

### For the chartered accountant

- **C1.** Is GST due from us on the whole price (we sell the computing and hosts supply us) or on our 20% only (we act for the host)? What applies to hosts not registered for GST (section 9(5) or reverse charge)?
- **C2.** Tax on what hosts are paid: TDS under section 194-O, or its number in the Income-tax Act, 2025 (rate, threshold, the rate without a PAN), and TCS under section 52 of the CGST Act.
- **C3.** Invoices: a tax invoice at each top-up, or a monthly one for what was used? Is our number series valid? What invoice or statement must a host get from us, or give us?
- **C4.** Free credit: is GST due on a session paid with it, which no one paid for (our books owe it today)? Is the host's share of that session our expense? May free credit expire after 90 days?
- **C5.** Is a credit note right when unused credit is refunded, and when a chargeback is lost?

## What each answer changes (ours: don't send)

| Question | If the answer is | What changes |
| --- | --- | --- |
| R1 | Allowed as built | Nothing: record the approval |
| R1 | Route is needed | Payouts stay locked until our turnover allows Route. Then a Route provider behind `PayoutProvider`: a linked account a host, and the weekly run makes transfers instead of RazorpayX payouts. The ledger stays |
| R2 | Renters must see who the host is | The verified name on the booking and the receipt: ADR 0077 (no names between people), the privacy text and the personal-data map change |
| R3 | More than PAN and UPI | Another check before the first payout, behind an interface like `PanVerifier`, its fields sealed and in the personal-data map; or Razorpay's own onboarding of linked accounts |
| R4 | Hosts bear it | The clawback that refunds already use (`host_receivable`, recovered before a payout) for chargebacks too, and the Host terms say so. Today we bear it |
| R5 | A key is forgotten after some time | `PayoutService.resend` stops by then and looks the payout up by our reference first. The costs go into Unit economics |
| L1, L2 | It needs the RBI's authorisation | No stored paid credit: each booking is charged by card or UPI and the unused part refunded, a new flow in `TopUps` and booking. The wallet stays for free credit |
| L2 | Paid credit must be valid for a set time, or must not be refundable | `legal.credit` settings, and refund requests off |
| L1, L2 | It may not pay a third person | We become the seller: we sell the computing and buy it from hosts. Terms, Host terms and invoices change; the ledger already fits |
| L3 | We would be a payment aggregator | This way can't run: an authorised aggregator has to onboard each host and split the payment, a new payment and payout provider |
| L4 | Duties we don't meet | Pages, terms and records, as listed in the answer |
| C1 | On our 20% only | Our tax invoice is for the fee alone: `Gst` taxes `platform_revenue` at the charge, a top-up gets a receipt, and the host's supply a document of its own |
| C2 | Other rates or thresholds | `legal.tds` settings only; then `LEGAL_TDS_CONFIRMED=true` |
| C2 | TCS applies | A deduction like TDS, a ledger account and a monthly export |
| C3 | Monthly invoices | `legal.invoicing.mode: monthly_usage`, already built |
| C4 | No GST on free-credit sessions | `SessionChargeService.taxOnCharge` leaves the free part out; Unit economics' "GST on free credit" becomes nothing |
| C4 | No expiry after 90 days | `legal.credit.free-expires-after` |
| C5 | Otherwise | The credit notes of refunds and chargebacks |
