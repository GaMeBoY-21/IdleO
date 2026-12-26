# Real services on your Mac

`./start.sh --real` runs IdleO with no fakes: people sign in with Firebase, pay with Razorpay's test mode, get email from Resend and keep files in Cloudflare R2. **No real money moves, and nothing here should cost anything:** the payments are test mode, and the code stops before a free plan runs out ([The limits](#the-limits)).

Do the sections in this order. Each ends with what goes in which file:

1. [Sign-in](#sign-in) (Firebase)
2. [Payments in](#payments-in) (Razorpay)
3. [Payouts](#payouts) (RazorpayX): **skip it for now**, it needs an activated account
4. [Email](#email) (Resend)
5. [Files](#files) (Cloudflare R2)
6. [Metrics and logs](#metrics-and-logs) (Grafana Cloud)
7. [Webhooks](#webhooks) (the tunnel)
8. [The checklist](#the-checklist)

**Keys go in two files on this Mac, typed in by you:** `control-plane/.env` and `web/.env.local`. Git ignores both. Never paste a key into a chat, a ticket or a commit. Close them to other users once: `chmod 600 control-plane/.env web/.env.local`.

Run `./start.sh --real` whenever you like. Until everything is in, it starts nothing and lists what's missing. Then it asks each service whether its keys work, and says which setting to fix.

`--real` has a database of its own (`idleo-real`), so your test data under plain `./start.sh` stays as it is, and pretend payments never mix with Razorpay's. `./start.sh --real --fresh` wipes only the real one.

## Sign-in

Google sign-in, codes by email and passwords, from your own Firebase project. The full steps are in [identity-provider-setup.md](identity-provider-setup.md), sections 1 to 8.

1. Open https://console.firebase.google.com and your project (or **Create a project**; the free **Spark** plan is enough).
2. **Authentication → Sign-in method:** turn on **Google**, and **Email/Password** with **Email link** on. Turn on **Phone** too (ADR 0068), and under **Phone numbers for testing** add a made-up number in India's range (for example `+91 99999 00001` with code `123456`): it signs in with no text sent and costs nothing. Identity Platform bills texts past a project's first 10 a day (India: US$0.07 each), so this stack asks for at most 10 codes a day (`limits.phone-codes-per-day` in application-real.yaml); set the SMS region policy and reCAPTCHA SMS defense as docs/decisions/0068-phone-sign-in-and-linking-ways-in.md's console steps say.
3. **Authentication → Settings → Authorised domains:** keep `localhost`. At S5, add `idleo.in`, `app.idleo.in`, `host.idleo.in` and `admin.idleo.in`.
4. **Project settings → General → Your apps → Web app:** copy `apiKey`, `authDomain` and `projectId`.

| File | Variable | Value |
| --- | --- | --- |
| `web/.env.local` | `VITE_FIREBASE_API_KEY` | `apiKey` |
| `web/.env.local` | `VITE_FIREBASE_AUTH_DOMAIN` | `authDomain` |
| `web/.env.local` | `VITE_FIREBASE_PROJECT_ID` | `projectId` |
| `control-plane/.env` | `IDENTITY_ISSUERS_0_ISSUERURI` | `https://securetoken.google.com/<projectId>` |
| `control-plane/.env` | `IDENTITY_ISSUERS_0_AUDIENCE` | `<projectId>` |

**Check it:** open http://localhost:3000 and press Continue with Google.

Sign-in codes go through Resend, not Firebase, at most 40 a day here (application-real.yaml).

## Payments in

Razorpay's test mode: its real checkout, with test cards and test UPI.

1. Sign up at https://dashboard.razorpay.com. Test mode needs no KYC.
2. Switch to **Test mode** (the toggle in the dashboard).
3. **Account & Settings → API Keys → Generate Key.** The secret is shown once.
4. **Account & Settings → Payment capture:** automatic, immediately.
5. Make up a webhook secret: run `openssl rand -hex 24`. The webhook itself is added in [Webhooks](#webhooks).

| File | Variable | Value |
| --- | --- | --- |
| `control-plane/.env` | `RAZORPAY_KEY_ID` | `rzp_test_…`; a live key is refused |
| `control-plane/.env` | `RAZORPAY_KEY_SECRET` | The key's secret |
| `control-plane/.env` | `RAZORPAY_WEBHOOK_SECRET` | The one you made up |

**Check it:** Credit → Add credit opens Razorpay's own checkout.

## Payouts

**Skip this until RazorpayX is activated.** On 2026-12-08 https://x.razorpay.com answered "Access denied", because RazorpayX isn't activated for our account. `--real` starts without it and says "Payouts: off until RazorpayX is activated".

While it's off:

- Nobody can add a UPI ID, and no payout is made, not even a pretend one.
- Hosts still earn. The host site says payouts aren't switched on yet, and that their earnings are kept.

Leave `RAZORPAYX_KEY_ID`, `RAZORPAYX_KEY_SECRET` and `RAZORPAYX_ACCOUNT_NUMBER` out of `control-plane/.env`, all three. With only some of them there, `--real` lists the rest as missing and doesn't start.

**Once it's activated,** this is RazorpayX's test mode, with its own pretend balance:

1. Sign in at https://x.razorpay.com. Click your user icon and switch to **Test Mode**.
2. On the dashboard, **+ Add test balance**: ₹1,000 is plenty.
3. **My Account & Settings → Developer Controls → Generate Key.**
4. **My Account & Settings → Banking:** copy test mode's account number. Live mode's is another one.
5. Make up a second webhook secret: `openssl rand -hex 24`.

| File | Variable | Value |
| --- | --- | --- |
| `control-plane/.env` | `RAZORPAYX_KEY_ID` | `rzp_test_…` |
| `control-plane/.env` | `RAZORPAYX_KEY_SECRET` | The key's secret |
| `control-plane/.env` | `RAZORPAYX_WEBHOOK_SECRET` | The second one you made up |
| `control-plane/.env` | `RAZORPAYX_ACCOUNT_NUMBER` | Test mode's account number |

**Check it:** the start no longer says payouts are off. Step 6 of the checklist pays one out.

## Email

Resend, with its own test sender until we have a domain. **The test sender delivers only to the address your Resend account was made with**, so sign in to IdleO with that address to get its email. Email to anyone else is skipped, and the log says so.

1. Sign up at https://resend.com with the address you'll sign in to IdleO with.
2. **API Keys → Create API Key**, permission **Sending access**.

| File | Variable | Value |
| --- | --- | --- |
| `control-plane/.env` | `MAIL_PASSWORD` | The API key, `re_…` |
| `control-plane/.env` | `NOTIFICATIONS_EMAIL_ONLY_TO` | That address |

**Check it:** top up (step 2 of the checklist) and look in your inbox, then in spam.

Sign-in codes come through Resend too, at most 40 a day.

## Files

Uploads, outputs and logs, in a Cloudflare R2 bucket. Cloudflare asks for a card before it turns R2 on, even on the free plan.

1. In https://dash.cloudflare.com, open **R2 object storage** and turn it on.
2. **Create bucket**, named exactly **`idleo-local`**, storage class **Standard** (the only free one), public access off. The name is fixed because **everything in this bucket is deleted after 7 days**.
3. On R2's **Overview**, copy the **Account ID**.
4. **Overview → Account Details → API Tokens → Manage → Create Account API token:** permission **Object Read & Write**, only the bucket `idleo-local`. Copy the **Access Key ID** and the **Secret Access Key**.
5. A second token, which sets the 7-day rule and gives each job its own short-lived key: **Manage account → Account API tokens → Create token → Custom token**, permission **Account → Workers R2 Storage → Edit**. Copy it.

| File | Variable | Value |
| --- | --- | --- |
| `control-plane/.env` | `SESSIONS_STORAGE_R2_ACCOUNT_ID` | The Account ID (step 3) |
| `control-plane/.env` | `SESSIONS_STORAGE_ACCESS_KEY_ID` | Access Key ID (step 4) |
| `control-plane/.env` | `SESSIONS_STORAGE_SECRET_ACCESS_KEY` | Secret Access Key (step 4) |
| `control-plane/.env` | `SESSIONS_STORAGE_R2_API_TOKEN` | The second token (step 5) |

Every start runs `scripts/real/bucket.py`. It sets the 7-day rule and which sites may upload, reads the rule back, and refuses to go on without it.

**Check it:** the start says `idleo-local: every file is deleted after 7 days`.

Two things stay on this Mac, in MinIO: the local database's backups, and the Windows app's development releases.

## Metrics and logs

Grafana Cloud, the stack you already have.

1. In https://grafana.com, open your stack → **OpenTelemetry → Configure**. Copy the endpoint and the instance id, and make a token.
2. Make the header's value in a terminal: `printf '%s' '<instance id>:<token>' | base64`.

| File | Variable | Value |
| --- | --- | --- |
| `control-plane/.env` | `OTLP_ENDPOINT` | `https://otlp-gateway-….grafana.net/otlp` |
| `control-plane/.env` | `OTLP_AUTHORIZATION` | `Basic ` and what step 2 printed |

**Check it:** in Explore → Metrics, `jvm_memory_used_bytes{job="control-plane-local"}` appears within two minutes. Your Mac reports as `control-plane-local`, so production's alerts and dashboards, which read `control-plane`, never count it.

**How much it uses.** Measured on this Mac on 2026-12-08, in plain `./start.sh`'s own Grafana, with two laptops and one job: **1,226 series** at the most, of the free plan's 10,000, and about 16 KB of logs for a start and that job, of 50 GB a month. `--real` sends the same, and a tenth of the traces. CI's suites send a few series to the same stack.

What Grafana Cloud itself counts is in your stack (`https://<stack>.grafana.net`): **Cost Management and Billing → Usage** ([how to read it](https://grafana.com/docs/grafana-cloud/cost-management-and-billing/understand-usage-cost/)). Nothing in the code stops this one, so look there once after the first day.

## Webhooks

Razorpay can't reach `localhost`, so `--real` opens a free Cloudflare quick tunnel. It needs no account. Install it once: `brew install cloudflared`.

**Only the webhook addresses are reachable through it.** Everything else of your Mac answers 404 (`scripts/real/webhooks.py`).

**The address is new at every start**, so paste it again each time. The start prints each one you need:

1. Razorpay's dashboard, test mode: **Account & Settings → Webhooks → + Add New Webhook** (or edit the one there).
   - URL: `https://<printed>.trycloudflare.com/v1/payments/razorpay/webhook`
   - Secret: your `RAZORPAY_WEBHOOK_SECRET`
   - Events: `payment.captured`, `payment.failed`, `order.paid`, `refund.processed`, `refund.failed` and every `payment.dispute.…`
2. Only once payouts are on: RazorpayX's dashboard, test mode: **My Account & Settings → Developer Controls → Webhooks**.
   - URL: `https://<printed>.trycloudflare.com/v1/payouts/razorpayx/webhook`
   - Secret: your `RAZORPAYX_WEBHOOK_SECRET`
   - Events: every `payout.…` and `fund_account.validation.…` it offers

Test mode asks for an OTP when you save a webhook: `754081`.

Razorpay refuses some tunnels (ngrok and loca.lt are on [its list](https://razorpay.com/docs/webhooks/validate-test/)). Cloudflare's isn't on the list, but Razorpay doesn't promise it either, and we haven't tried it yet. If it's refused, say so; Razorpay suggests `zrok`. Top-ups work without any webhook, because the control plane also asks Razorpay itself.

**Resend's bounces, optionally:** add `https://<printed>.trycloudflare.com/v1/email-events/resend` as a webhook in Resend, and put its `whsec_…` in `NOTIFICATIONS_EMAIL_WEBHOOK_SECRET`.

## The limits

| Service | Free plan | `--real` stops at | What happens then |
| --- | --- | --- | --- |
| R2 storage | 10 GB | 8 GB (a warning at 7 GB) | New uploads and sessions are refused: "Test storage is full; files are cleared after 7 days". Running sessions are stopped |
| R2 writes and lists (Class A) | 1 million a month | 25,000 a day | Refused until midnight UTC |
| One upload, one person | — | 1 GB, 2 GB in all | Refused |
| Resend | 100 emails a day, 3,000 a month | 95 a day, of which 40 sign-in codes | A notice isn't sent, and is tried again, so it goes the next day; a code is refused, and the page says to use a password or Google |
| Firebase | 50,000 people a month, 10 texts a day | 10 phone codes a day asked through the app (application-real.yaml); test numbers send none | A code past it is refused, and the page says to use Google or email |
| Grafana Cloud | 10,000 series, 50 GB of logs, 50 GB of traces a month | — | See the figures above |

- **Storage** is counted from our own records of uploads. Everything else in the bucket is counted from a listing, taken once a day, and every two minutes while a session runs, because a laptop writes to the bucket directly.
- **Writes** include the browser's upload parts (counted as each link is made) and the laptops' (counted from the listing).
- The start prints each meter. The admin console's control room shows them too, under Health.
- `--fresh` keeps today's counts.
- The limits are in `control-plane/src/main/resources/application-real.yaml`. Production refuses them, and every other profile refuses R2 or Resend without them (`ProductionSettingsGuard`).
- **Resend's month:** 95 a day for a whole month is 2,850, so the daily limit covers it. Resend also counts email it receives for you; we use none.

Anything else that uses the same Cloudflare or Resend account isn't counted here.

## The checklist

Start with `./start.sh --real`, and add this start's webhook address to Razorpay (and RazorpayX's, once payouts are on).

**Before step 1:** sign in with the address Resend delivers to. The two laptops' approval pages open by themselves: approve both within 10 minutes, at about ₹60 an hour each, so a short job earns enough to pay out. They become active by themselves a minute later.

Then make yourself an admin, with the stack running, from `control-plane/`. The console is http://localhost:3004/admin/.

```
COMPOSE_PROJECT_NAME=idleo-real OPERATOR=nikki ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=local,ops -Dspring-boot.run.arguments="grant-admin <your address> --reason 'local admin' --role owner"
```

1. **Sign in.** With Google at http://localhost:3000. Sign out, then sign in with a code sent by email.
2. **Top up ₹500, twice.** Credit → Add credit.
   - By UPI: `success@razorpay`.
   - By card: `4100 2800 0000 1007`, any CVV and future date, then any OTP of 4 to 10 digits ([test cards](https://razorpay.com/docs/payments/payments/test-card-details/)).
   - In Razorpay's dashboard, the webhook shows as delivered. In Credit's history each payment appears **once**, and the credit is ₹1,000.
3. **Book a job** of two minutes or more. Credit shows the amount held while it runs. At the end, the session's charge matches what left your credit, and the PDF in Credit's documents opens.
4. **Email.** "Top-up confirmed" and the finished session's email are in your inbox.
5. **Files.** Upload a small file for a job, then download its outputs. The links start with `https://<account id>.r2.cloudflarestorage.com`.
6. **A payout. Skip it until RazorpayX is activated;** it's on the S5 list ([deploying.md](deploying.md#going-live-s5)).
   - On the host site, Payout details: give a PAN and a UPI ID.
   - In the console, Payouts → Verification: confirm the PAN.
   - Two minutes after the job's bill, Payouts → Prepare a batch now, then Release. With no second admin, it goes out by itself after a minute. (A UPI ID that was changed waits 48 hours, so give the right one first.)
   - In RazorpayX's dashboard the payout is `processing`. Test mode never moves it on by itself: move it to **processed** there. Its webhook arrives, and the host's Earnings shows it as paid.
7. **A refund.** Credit → Refund unused credit, ₹100. In the console, Refunds → approve. Razorpay's dashboard shows the refund, and Credit's history shows it once.

Afterwards, in the console: Payments → Run a day now for today finds nothing wrong.

## When something's wrong

| What you see | What to do |
| --- | --- |
| The start lists a service with a setting | Copy that value again: a missing character is the usual cause |
| "R2 didn't list the bucket" | The bucket key (step 4 of Files) is wrong, or isn't for `idleo-local` |
| "Test storage is full" | Delete files in My files, or wait: each goes 7 days after it was uploaded |
| A webhook shows as failed in Razorpay | The address is from an earlier start, or the secret differs from the one in `.env` |
| A laptop's link expired | Stop, and run `./start.sh --real` again |
| No email | The address isn't Resend's own (`logs/control-plane.log` says "not sent"), or it's in spam |

## What's still simulated

**The GPUs.** A Mac has no NVIDIA GPU, so jobs run on the development runner, and the start and a line at the top of each screen say so. Real GPU jobs run on a Windows laptop ([windows-laptop-test.md](../windows-laptop-test.md)).

The fakes of Razorpay, sign-in and email stay for the automated tests, and for plain `./start.sh`.
