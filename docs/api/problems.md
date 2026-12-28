# API problem types

<!-- Generated from control-plane/src/main/java/com/idleo/controlplane/Problem.java by ProblemCatalogTests. Don't edit by hand: ./mvnw test -Dtest=ProblemCatalogTests -Dproblems.write=true -->

Every error from the API is an RFC 9457 problem detail (`application/problem+json`). Its `type` is one of the relative URIs below, `/problems/<slug>`, and never changes once published: clients branch on it, never on `title` or `detail`. The status always matches the table. `detail` says what happened this time, in words for a person. A `validation-failed` problem also has `errors`, each with a `field` (such as `params.epochs`) and a `detail`. See ADR 0019.

| Type | Status | Title | When it happens |
| --- | --- | --- | --- |
| `/problems/validation-failed` | 400 | The request has invalid fields | A field is missing, has the wrong type or is out of range. `errors` names each field, for example `params.epochs`, and what's wrong with it. |
| `/problems/malformed-request` | 400 | The request can't be read | The body isn't valid JSON, a required header is missing, or a path or query value has the wrong type. |
| `/problems/unauthenticated` | 401 | Sign-in required | No bearer token was sent, or it's invalid or has expired. Sign in again and retry. |
| `/problems/account-suspended` | 403 | Account suspended | The account is suspended, so nothing can be done with it until it's reinstated. |
| `/problems/email-not-verified` | 403 | Email not verified | The sign-in's email address isn't verified yet. |
| `/problems/invite-required` | 403 | Invite code required | Access is by invitation. Until the account is activated with an invite code, only reading and changing the account itself and activating it are allowed. |
| `/problems/invite-invalid` | 400 | Invite code not accepted | The code isn't one that can be used: it's wrong, already used or expired. The response never says which. |
| `/problems/side-not-unlocked` | 403 | Not open for this account yet | Renting and hosting are each unlocked by an invite code while access is by invitation (ADR 0058). The detail says which side this needs; another code unlocks it. Reading, stopping, pausing, removing and downloading are never refused for it. |
| `/problems/terms-not-accepted` | 403 | Accept the Terms first | Booking, uploading and adding or pricing a laptop need the current Terms and privacy notice accepted, which only a person signed in in a browser can do. The detail says where. Reading, stopping, pausing, removing and downloading are never refused for it. |
| `/problems/notices-changed` | 409 | The Terms or privacy notice changed | The versions accepted aren't the ones in force any more. Read GET /v1/me's `notices` and accept those. |
| `/problems/age-not-confirmed` | 422 | Age not confirmed | An account is only for people of the minimum age in `notices.minimumAge`; confirm it with the first acceptance. |
| `/problems/username-required` | 403 | Choose a username first | Every account has a username, which is how people on IdleO see each other (ADR 0077). Until the account chooses one with PUT /v1/me/username, only the calls that set an account up are open. |
| `/problems/username-taken` | 409 | Username taken | Someone has that username, or had it: a name is never given to anyone else. `suggestions` lists free names like it. |
| `/problems/username-reserved` | 422 | Username kept for IdleO | That name is one of ours, a word the sites use, or one nobody may have. `suggestions` lists free names. |
| `/problems/username-invalid` | 422 | Username not allowed | A username is 3 to 20 of the letters a to z, digits, and single '.' or '_' between them, starting with a letter, and holds no phone number, email address or way to pay or message. The detail says what to change. |
| `/problems/username-change-too-soon` | 409 | Username changed recently | A username can change once every 30 days. `changeableFrom` says when it next can. |
| `/problems/message-holds-contact-details` | 422 | Contact details held back | Contact details and payments stay on IdleO (ADR 0078): a message with a phone number, an email address, a UPI ID, a way to pay or another messaging app isn't sent. `kind` says which; edit it and send again. |
| `/problems/messages-blocked` | 409 | Messages blocked | One of you blocked the other, so nothing more can be sent in this conversation. What's there can still be read; whoever blocked can unblock. |
| `/problems/messages-restricted` | 403 | Messages restricted | Trust & Safety has stopped this account sending messages for a while. `until` says when it can again; reading goes on. |
| `/problems/too-many-messages` | 429 | Too many messages | More messages than the limit allows: a few a minute in one conversation, more across them, and a day's most, lower for an account under a week old. Retry-After says how many seconds to wait. |
| `/problems/fresh-sign-in-required` | 403 | Sign in again first | This needs a sign-in in the last 10 minutes, in a browser. Sign out, sign in again, and retry. |
| `/problems/number-check-required` | 403 | Continue with a code sent to your email | This account's phone number hadn't signed in for a long time, and numbers are given to new people, so the account wants one sign-in with a code sent to its own email: Google, a password and the phone can't do it. After that, add the number again in Account. |
| `/problems/email-required` | 403 | Add your email first | Before the first top-up or payout, add an email to the account and verify it, once: receipts, invoices, security notices and account recovery go to it. |
| `/problems/account-check-required` | 403 | Support has to check the account | The account was signed in to by a phone number that had been unused for a long time, and it has no email to check with. Top-ups, payouts and changes to the ways in wait until support has checked it. |
| `/problems/number-refused` | 403 | This number can't sign in to this account | Support checked the account this number signed in to and found the number isn't the account's any more, so it can't sign in to it. If the account is yours, sign in with its other way in, or write to support from the Contact page. |
| `/problems/last-way-in` | 409 | That's the last way in | Removing it would leave no way to sign in. Add another way in first. |
| `/problems/email-kept` | 409 | The email can be changed, not removed | Receipts, invoices, security notices and account recovery go to the account's email, so it can be changed to another address but not removed. |
| `/problems/phone-codes-paused` | 503 | Phone sign-in is paused for now | We've sent as many sign-in codes as we send in a day. Use Google or your email for now; `Retry-After` says when codes start again. |
| `/problems/email-codes-paused` | 503 | Codes by email are paused for now | We've sent as many sign-in codes by email as we send in a day. Sign in with your password or Google for now; `Retry-After` says when codes start again. |
| `/problems/email-code-not-sent` | 503 | The code couldn't be sent | The sign-in provider or the mail server didn't answer. Ask for a new code in a moment, or sign in another way. |
| `/problems/email-code-wrong` | 400 | That code isn't right | Check the 6 digits in the newest email from us. A code takes five tries; the detail says how many are left. |
| `/problems/email-code-ended` | 410 | That code doesn't work any more | A code works once, for 10 minutes and five tries, and a newer one replaces it. Send a new one. |
| `/problems/account-has-history` | 409 | Both accounts have been used | The other account has money, sessions, laptops, payouts or an open report, so it can't be closed to move its email or number. Ask support; accounts with history are never merged by code. |
| `/problems/sign-in-proof-invalid` | 400 | That sign-in can't be used | The other account's sign-in is missing, expired, not recent, or is this same account. Sign in to it again and retry. |
| `/problems/export-in-progress` | 409 | An export is being made | Your last export isn't ready yet. One is made at a time; it's emailed when it is. |
| `/problems/export-too-soon` | 429 | One export a day | An export can be asked for once a day. `Retry-After` says when the next one can be. |
| `/problems/deletion-blocked` | 409 | The account can't be deleted yet | Something has to end first. `blockers` lists each, with what to do. |
| `/problems/deletion-already-requested` | 409 | Deletion already asked for | This account's deletion is already waiting for its email confirmation, or scheduled. |
| `/problems/deletion-link-invalid` | 400 | That link doesn't work | The link isn't one that can be used: it's wrong, used already or expired. The response never says which. |
| `/problems/no-deletion-pending` | 409 | No deletion to cancel | The account isn't waiting to be deleted, or its erasure has already begun. |
| `/problems/message-looks-automated` | 422 | That looked automated | The message was sent faster than a person writes, or a field people don't see was filled. Wait a moment, then send it again. |
| `/problems/too-many-attempts` | 429 | Too many attempts | Too many invite codes were tried in the last hour. Wait, then try again. |
| `/problems/browser-sign-in-required` | 403 | Sign in with a browser for this | No API key, whatever its scopes, can make keys or approve a CLI sign-in; change the account, its ways of signing in, its secrets or its notification choices; accept terms; add, remove or price a laptop; add credit or ask for it back; or reach payout details or the account's exported data. Do it in the web app, signed in. |
| `/problems/api-key-read-only` | 403 | This key can only read | A read key can only make GET requests (and revoke itself). Use a full key to change anything. |
| `/problems/api-key-scope` | 403 | This key wasn't made for that | The key doesn't have the scope this call needs, which `detail` names. Make a key that has it on Account. |
| `/problems/key-limit-reached` | 409 | Over this key's monthly limit | The booking could cost more than the key has left of its monthly limit. A session that hasn't settled counts as the most it may cost. Book with a lower maximum spend, or with another key. |
| `/problems/access-denied` | 403 | Access denied | The caller may not do this. |
| `/problems/not-found` | 404 | Not found | There's nothing at this address, or it belongs to someone else. |
| `/problems/method-not-allowed` | 405 | Method not allowed | This address doesn't take that HTTP method. |
| `/problems/not-acceptable` | 406 | Not acceptable | The response can't be given in any media type the request's Accept header allows. |
| `/problems/unsupported-media-type` | 415 | Unsupported media type | The body's Content-Type isn't one this address takes; send application/json. |
| `/problems/notification-locked` | 422 | That notification can't be turned off | Messages about money and safety are always on, by email and in the app: stopped for credit or the spending cap, a host lost, a laptop offline, payouts and top-ups, and a new device signing in. |
| `/problems/too-many-api-keys` | 409 | Too many API keys | A person can have at most 20 keys that aren't revoked. Revoke one you no longer use first. |
| `/problems/authorization-pending` | 400 | Waiting for approval | The CLI sign-in or host link hasn't been approved in the web app yet. Keep polling at the interval it gave (RFC 8628's authorization_pending). |
| `/problems/host-link-denied` | 400 | Link denied | The person who opened the link said it isn't their laptop, so it was denied. The agent should stop polling; link again from the app on the laptop if it was a mistake. |
| `/problems/host-link-expired` | 400 | Link expired or used | The link has expired (links last 10 minutes), or its enrolment code was already handed out. Link again from the app on the laptop. |
| `/problems/host-link-approved` | 409 | Link already approved | This laptop was already linked, so the link can't be denied. To take it back, remove it from Hosting. |
| `/problems/cli-login-expired` | 400 | CLI sign-in expired or used | The CLI sign-in has expired, or its key was already handed out. Start a new one with idleo login (RFC 8628's expired_token). |
| `/problems/rate-limited` | 429 | Too many requests | More requests than the limit allows: 60 a minute for each person, counted once for a session's event stream and its logs. Retry-After says how many seconds to wait. |
| `/problems/idempotency-key-invalid` | 400 | Idempotency-Key missing or invalid | A create request needs an Idempotency-Key header: 1 to 255 visible ASCII characters, without spaces. |
| `/problems/request-in-progress` | 409 | Request still in progress | A request with this Idempotency-Key is still being processed. Retry shortly with the same key. |
| `/problems/secret-shown-once` | 409 | Already created; its secret was shown once | A request with this Idempotency-Key already created it, and its secret was shown only in that first answer. Revoke it (the detail names it) and create another. |
| `/problems/idempotency-key-reused` | 422 | Idempotency-Key used for another request | This Idempotency-Key was already used with a different request body. Use a new key for a new request. |
| `/problems/version-required` | 428 | If-Match required | A change needs If-Match with the ETag from the last read of the resource. |
| `/problems/version-stale` | 412 | Changed since it was read | The resource changed since the ETag in If-Match was read. Read it again and retry. |
| `/problems/insufficient-credit` | 402 | Not enough credit | The booking's hold (30 minutes at the maximum price, up to the maximum spend) is more than the available credit. |
| `/problems/no-gpu-free` | 409 | No GPU is free | The booking left out its price ceiling, so the server uses the highest price among the GPUs that fit right now, and none fits right now. Nothing was created; try again shortly, or set a ceiling. |
| `/problems/gpu-gone` | 409 | That GPU isn't free any more | The GPU the booking picked was rented by someone else, paused by its owner or went offline since it was listed. Nothing was created and nothing was charged. `state` says which (`in-use`, `paused`, `offline`, or `unknown` when we can't tell just now), and `similar` lists up to 3 GPUs free now that could run the job: we never put one in its place unasked. |
| `/problems/gpu-price-changed` | 409 | That GPU's price changed | The GPU the booking picked isn't at the price in `gpuPricePerHour` any more. Nothing was created: `pricePerHour` is what it costs now, in `currency`; book again with it if that suits you. |
| `/problems/gpu-cannot-run` | 409 | That GPU can't run this job | The GPU the booking picked lacks something the job needs. Nothing was created. `missing` says what (`gpu-memory`, `memory`, `disk` or `driver`), and `similar` lists up to 3 GPUs free now that could run it. |
| `/problems/own-gpu` | 409 | That's your own laptop | The GPU the booking picked is on a laptop of the same account. Nobody rents their own: pick another. |
| `/problems/rates-changed` | 409 | Exchange rates changed | The booking named the exchange rates it was quoted, and they aren't the current ones any more. Nothing was created: quote it again to see the new price. |
| `/problems/country-not-open` | 403 | Not open in your country yet | IdleO isn't open for this in the account's country yet. Leave an email address at POST /v1/public/country-waitlist to be told when it is. |
| `/problems/country-change-refused` | 409 | Your country can't be changed now | The account holds money in its country's currency, or has a laptop listed there, so it stays in that country. The detail says which. |
| `/problems/account-under-review` | 409 | We're checking your account | Something about the account waits for a person here to look at it, and this can't be done meanwhile. Nothing is lost: it carries on once they have. |
| `/problems/session-not-cancellable` | 409 | Session can't be cancelled | Only a session that hasn't run (REQUESTED, MATCHED or PROVISIONING) can be cancelled; stop a running one. |
| `/problems/session-not-running` | 409 | Session isn't running | Only a RUNNING session can be stopped: cancel one that hasn't started; one that has ended can't be stopped. |
| `/problems/outputs-not-ready` | 409 | Outputs not ready | Outputs can be downloaded once the session is COMPLETED or FAILED. |
| `/problems/input-not-accepted` | 400 | Template takes no such input | The input doesn't take this kind: an upload where it takes only a link, or a link where it takes only an upload. |
| `/problems/site-not-allowed` | 400 | That site can't be on the job's list | A site added to what the job reaches isn't one it may be given (ADR 0081): an address, a name no public site has, a wildcard deeper than one level or over a whole public suffix, more than 10 sites, or any site with no internet. The detail and the field say which. |
| `/problems/token-in-parameter` | 400 | That looks like a token | A parameter or the command holds what looks like a token (Hugging Face, GitHub, AWS, OpenAI and others). Parameters are kept and shown with the session. Take it out, save it on Account, Secrets, and name it in the booking's `secrets`. |
| `/problems/secrets-unavailable` | 503 | Secrets can't be saved yet | Saving secrets isn't switched on here yet. Nothing was kept. |
| `/problems/too-many-secrets` | 409 | Too many secrets | The account keeps as many secrets as it may. Delete one that's no longer used. |
| `/problems/secret-in-use` | 409 | A session is using this secret | A session that hasn't ended names this secret. Stop the session first; to stop the token itself at once, revoke it where it was made. |
| `/problems/input-not-usable` | 422 | That isn't what this input needs | The upload is ready, but its files aren't what the template needs for this input (a folder without config.json for a model, a file of the wrong kind), or a zip that can't be read. The detail says what to upload instead. |
| `/problems/input-required` | 400 | Input required | An input the template needs is missing: give it an upload or a link. |
| `/problems/input-too-large` | 400 | Input too large | The upload is larger than the input takes. |
| `/problems/upload-not-ready` | 409 | Upload not ready | The upload can't be used as an input until it's ready, and can't be completed or get fresh part links once it's no longer pending: it may have failed, expired or been deleted. |
| `/problems/upload-parts-invalid` | 400 | Upload parts don't make the file | A part is missing or its ETag doesn't match what storage holds, or the finished file isn't the size the upload declared; a wrong size fails the upload. |
| `/problems/upload-in-use` | 409 | Upload in use | A session that hasn't ended uses this upload as an input; delete it once the session ends. |
| `/problems/upload-quota-exceeded` | 409 | Upload quota reached | Pending and ready uploads together would be more than the per-renter quota; delete some first. |
| `/problems/storage-full` | 409 | Storage is full | Our file storage takes no new upload or session just now, whoever asks; the detail says when it will. Only a development stack on a free storage plan answers this. |
| `/problems/too-many-new-sessions` | 429 | Too many new sessions | More sessions booked in the last hour than the limit: 10, or 2 for an account less than a day old. Retry-After says when the next one may be booked. |
| `/problems/too-many-sessions` | 409 | Too many sessions at once | A person may have at most 3 sessions that haven't ended. Wait for one to finish, or stop one. |
| `/problems/too-many-streams` | 429 | Too many open streams | This renter already has the most event streams open at once; close one first. |
| `/problems/payments-unavailable` | 503 | Payments unavailable | Top-ups can't be taken just now: payments aren't set up here, or Razorpay can't be reached. No money moved. Try again later. |
| `/problems/top-up-out-of-limits` | 422 | Top-up outside the limits | The amount is below the smallest top-up or above the largest, or it would take today's top-ups or the bought credit you hold past their limits. The detail says which, and by how much. |
| `/problems/too-many-failed-payments` | 429 | Too many failed payments | More than 5 payments failed in the last hour, so top-ups are paused for an hour. Retry-After says when the next one may be tried. |
| `/problems/payment-not-verified` | 422 | Payment not verified | The payment's signature doesn't check out, or Razorpay says the payment isn't a captured one for this top-up's order, amount and currency. No credit was added for it. |
| `/problems/refund-already-requested` | 409 | A refund is already on its way | One refund of bought credit at a time: the last one is still waiting for us or for your bank. |
| `/problems/nothing-to-refund` | 422 | No bought credit to refund | Only credit you bought can go back, and only to where you paid from; free credit can't be paid out. |
| `/problems/billing-details-required` | 409 | Billing details needed | Before your first top-up, say which state you're in (and, for a business invoice, your GSTIN): it decides the GST on your invoice. |
| `/problems/pan-required` | 409 | Verified PAN needed | You've bought more credit this financial year than can be bought without a PAN. Give your PAN in Payout details and buy more once it's verified. |
| `/problems/verified-pan-required` | 403 | Verify your PAN to use your own image | Your own container images are for renters with a verified PAN. Give yours in Payout details; once it's verified you can check and run your own image. |
| `/problems/image-not-ready` | 409 | Image not checked yet | The image can't be booked until its check has completed: it's still being checked, the check didn't finish (check it again), or a private image's token was deleted after 30 days unused. |
| `/problems/image-blocked` | 422 | Image blocked | The image didn't pass its check, or was blocked since: the detail says why. It can't run on IdleO. |
| `/problems/payouts-unavailable` | 503 | Payouts unavailable | UPI IDs can't be checked just now: payouts aren't set up here, or RazorpayX can't be reached. Nothing changed. Try again later. |
| `/problems/pan-not-verified` | 409 | PAN not verified yet | A UPI ID is checked against the name on your PAN, so your PAN has to be verified first. |
| `/problems/pan-already-verified` | 409 | PAN already verified | Your PAN is verified. To change it, write to us from Help. |
| `/problems/too-many-upi-checks` | 429 | Too many UPI ID checks | Each check asks your bank, so a few a day are allowed. Retry-After says when the next may be made. |
| `/problems/upi-check-not-usable` | 409 | That check can't be used | Only the latest check of an active UPI ID, made in the last hour, can become where payouts go. Check the UPI ID again. |
| `/problems/payout-in-progress` | 409 | A payout is on its way | A payout to your UPI ID hasn't finished yet. Wait for it to arrive or come back first. |
| `/problems/host-busy` | 409 | The host is running a session | A host can't be removed while it has a session that hasn't ended. Pause it so it takes no new work, and remove it when the session is over. |
| `/problems/host-removed` | 410 | The host was removed | This host was removed and never comes back; add the laptop again to rent it out. |
| `/problems/host-no-gpu` | 409 | The host hasn't reported a GPU | A price can only be suggested once the host's agent has connected and reported its GPU. |
| `/problems/host-offline` | 409 | The host isn't connected | This laptop isn't connected right now. Open IdleO on it, then try again. |
| `/problems/self-test-running` | 409 | A self-test is already running | This laptop is already running a self-test. Wait for it to finish. |
| `/problems/self-test-limit` | 429 | Too many self-tests today | This laptop has run its self-test 6 times in the last 24 hours. Try again later. |
| `/problems/pause-too-long` | 400 | The pause is too long | A pause with an end must end within 7 days from now. Pause until you resume it for longer. |
| `/problems/no-agent-release` | 404 | No release yet | The Windows app hasn't been released yet, so there's nothing to download. Try again later. |
| `/problems/install-events-full` | 422 | Too many events for this install | One install can send at most 200 events in all. Nothing from this request was kept. |
| `/problems/request-too-large` | 413 | The request is too large | The body is bigger than this call accepts. Send less at once. |
| `/problems/session-not-rateable` | 409 | This session can't be rated | Only a session that ran for at least a minute can be rated. |
| `/problems/rating-closed` | 409 | Too late to rate this session | A session can be rated within 7 days of ending, and its rating changed within 7 days of being given. |
| `/problems/report-window-closed` | 409 | Too late to report this session | A problem with a session can be reported within 7 days of it ending. |
| `/problems/report-already-open` | 409 | This session already has an open report | A session has one report, and this one is open: we'll reply to it. |
| `/problems/report-already-made` | 409 | This session has already been reported | A session can be reported once. Its report was resolved, and what we decided is in Account, Reports. |
| `/problems/admin-code-invalid` | 400 | Code not accepted | The authenticator code or recovery code is wrong, or was already used. The fifth wrong code in 15 minutes locks admin access until an operator grants it again. |
| `/problems/second-factor-exists` | 409 | Second factor already set up | The admin's authenticator is already set up, and its secret is never shown again. Sign in with a code from it, or a recovery code. |
| `/problems/second-factor-missing` | 409 | Second factor not set up | Set up the authenticator first: ask for a secret, then confirm it with a code from the app. |
| `/problems/admin-permission-required` | 403 | You don't have the permission for this | The admin's roles don't include what this needs. `permission` names it; an Owner can grant a role that has it. |
| `/problems/step-up-required` | 403 | Confirm it's you | This action needs a passkey or a code given in the last five minutes. Give one, then send the same request again with the same Idempotency-Key. |
| `/problems/passkey-not-accepted` | 400 | Passkey not accepted | The passkey didn't check out, or its challenge is used or too old. Try again; a wrong one counts as a wrong code. |
| `/problems/action-refused` | 409 | Action refused | An admin action was refused and nothing changed. The detail says why: a host without a valid certificate, say, or a reversal the wallet's available credit can't cover. |
| `/problems/paused` | 503 | Paused | We've paused this part of IdleO for a while, such as new bookings or top-ups. `flag` names what's paused and the detail says when we expect it back; Retry-After says when to try again. Running sessions carry on. |
| `/problems/maintenance` | 503 | Down for maintenance | IdleO is read-only while we do maintenance: you can look at everything, but changes wait. The detail says when we expect to finish; Retry-After says when to try again. Running sessions carry on. |
| `/problems/storage-unavailable` | 503 | Storage unavailable | Our file storage can't be reached just now, so uploads, outputs and logs can't be read or written. Sessions keep running. Retry-After says when to try again. |
| `/problems/internal-error` | 500 | Internal error | Something failed on our side. Nothing about it is in the response; it's logged for us. |
