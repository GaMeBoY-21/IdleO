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
3. The accountant has answered the LEGAL(confirm) tables in ADR 0039 and ADR 0040.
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
