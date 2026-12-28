package com.idleo.controlplane;

import java.net.URI;
import org.springframework.http.HttpStatus;

/**
 * Every kind of error the API returns, in one place (ADR 0019). Each has a stable slug, its
 * HTTP status and a fixed title; a problem detail's {@code type} is the relative URI {@code /problems/<slug>} (RFC
 * 9457 section 3.1.1), so clients branch on it: the web app picks its message, the CLI its exit code and the SDK its
 * exception class. The {@code detail} says what happened this time. Thrown only through {@link ApiProblem#of}; {@code
 * docs/api/problems.md} is written from this list, and a test fails when the two differ.
 *
 * <p>Slugs never change once published. Another person's session or upload is {@link #NOT_FOUND}, never a 403, so
 * ids can't be probed.
 */
public enum Problem {

    // Requests and accounts.
    VALIDATION_FAILED(
            "validation-failed",
            HttpStatus.BAD_REQUEST,
            "The request has invalid fields",
            "A field is missing, has the wrong type or is out of range. `errors` names each field, for example "
                    + "`params.epochs`, and what's wrong with it."),
    MALFORMED_REQUEST(
            "malformed-request",
            HttpStatus.BAD_REQUEST,
            "The request can't be read",
            "The body isn't valid JSON, a required header is missing, or a path or query value has the wrong type."),
    UNAUTHENTICATED(
            "unauthenticated",
            HttpStatus.UNAUTHORIZED,
            "Sign-in required",
            "No bearer token was sent, or it's invalid or has expired. Sign in again and retry."),
    ACCOUNT_SUSPENDED(
            "account-suspended",
            HttpStatus.FORBIDDEN,
            "Account suspended",
            "The account is suspended, so nothing can be done with it until it's reinstated."),
    EMAIL_NOT_VERIFIED(
            "email-not-verified",
            HttpStatus.FORBIDDEN,
            "Email not verified",
            "The sign-in's email address isn't verified yet."),
    INVITE_REQUIRED(
            "invite-required",
            HttpStatus.FORBIDDEN,
            "Invite code required",
            "Access is by invitation. Until the account is activated with an invite code, only reading and "
                    + "changing the account itself and activating it are allowed."),
    INVITE_INVALID(
            "invite-invalid",
            HttpStatus.BAD_REQUEST,
            "Invite code not accepted",
            "The code isn't one that can be used: it's wrong, already used or expired. The response never says which."),
    SIDE_NOT_UNLOCKED(
            "side-not-unlocked",
            HttpStatus.FORBIDDEN,
            "Not open for this account yet",
            "Renting and hosting are each unlocked by an invite code while access is by invitation (ADR 0058). The "
                    + "detail says which side this needs; another code unlocks it. Reading, stopping, pausing, removing "
                    + "and downloading are never refused for it."),
    TERMS_NOT_ACCEPTED(
            "terms-not-accepted",
            HttpStatus.FORBIDDEN,
            "Accept the Terms first",
            "Booking, uploading and adding or pricing a laptop need the current Terms and privacy notice accepted, "
                    + "which only a person signed in in a browser can do. The detail says where. Reading, stopping, "
                    + "pausing, removing and downloading are never refused for it."),
    NOTICES_CHANGED(
            "notices-changed",
            HttpStatus.CONFLICT,
            "The Terms or privacy notice changed",
            "The versions accepted aren't the ones in force any more. Read GET /v1/me's `notices` and accept those."),
    AGE_NOT_CONFIRMED(
            "age-not-confirmed",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Age not confirmed",
            "An account is only for people of the minimum age in `notices.minimumAge`; confirm it with the first "
                    + "acceptance."),
    USERNAME_REQUIRED(
            "username-required",
            HttpStatus.FORBIDDEN,
            "Choose a username first",
            "Every account has a username, which is how people on IdleO see each other (ADR 0077). Until the account "
                    + "chooses one with PUT /v1/me/username, only the calls that set an account up are open."),
    USERNAME_TAKEN(
            "username-taken",
            HttpStatus.CONFLICT,
            "Username taken",
            "Someone has that username, or had it: a name is never given to anyone else. `suggestions` lists free "
                    + "names like it."),
    USERNAME_RESERVED(
            "username-reserved",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Username kept for IdleO",
            "That name is one of ours, a word the sites use, or one nobody may have. `suggestions` lists free names."),
    USERNAME_INVALID(
            "username-invalid",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Username not allowed",
            "A username is 3 to 20 of the letters a to z, digits, and single '.' or '_' between them, starting with a "
                    + "letter, and holds no phone number, email address or way to pay or message. The detail says what "
                    + "to change."),
    USERNAME_CHANGE_TOO_SOON(
            "username-change-too-soon",
            HttpStatus.CONFLICT,
            "Username changed recently",
            "A username can change once every 30 days. `changeableFrom` says when it next can."),
    MESSAGE_HOLDS_CONTACT_DETAILS(
            "message-holds-contact-details",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Contact details held back",
            "Contact details and payments stay on IdleO (ADR 0078): a message with a phone number, an email address, a"
                    + " UPI ID, a way to pay or another messaging app isn't sent. `kind` says which; edit it and send"
                    + " again."),
    MESSAGES_BLOCKED(
            "messages-blocked",
            HttpStatus.CONFLICT,
            "Messages blocked",
            "One of you blocked the other, so nothing more can be sent in this conversation. What's there can still be"
                    + " read; whoever blocked can unblock."),
    MESSAGES_RESTRICTED(
            "messages-restricted",
            HttpStatus.FORBIDDEN,
            "Messages restricted",
            "Trust & Safety has stopped this account sending messages for a while. `until` says when it can again;"
                    + " reading goes on."),
    TOO_MANY_MESSAGES(
            "too-many-messages",
            HttpStatus.TOO_MANY_REQUESTS,
            "Too many messages",
            "More messages than the limit allows: a few a minute in one conversation, more across them, and a day's"
                    + " most, lower for an account under a week old. Retry-After says how many seconds to wait."),
    FRESH_SIGN_IN_REQUIRED(
            "fresh-sign-in-required",
            HttpStatus.FORBIDDEN,
            "Sign in again first",
            "This needs a sign-in in the last 10 minutes, in a browser. Sign out, sign in again, and retry."),
    NUMBER_CHECK_REQUIRED(
            "number-check-required",
            HttpStatus.FORBIDDEN,
            "Continue with a code sent to your email",
            "This account's phone number hadn't signed in for a long time, and numbers are given to new people, so the "
                    + "account wants one sign-in with a code sent to its own email: Google, a password and the phone can't do it. After "
                    + "that, add the number again in Account."),
    EMAIL_REQUIRED(
            "email-required",
            HttpStatus.FORBIDDEN,
            "Add your email first",
            "Before the first top-up or payout, add an email to the account and verify it, once: receipts, invoices, "
                    + "security notices and account recovery go to it."),
    ACCOUNT_CHECK_REQUIRED(
            "account-check-required",
            HttpStatus.FORBIDDEN,
            "Support has to check the account",
            "The account was signed in to by a phone number that had been unused for a long time, and it has no email "
                    + "to check with. Top-ups, payouts and changes to the ways in wait until support has checked it."),
    NUMBER_REFUSED(
            "number-refused",
            HttpStatus.FORBIDDEN,
            "This number can't sign in to this account",
            "Support checked the account this number signed in to and found the number isn't the account's any more, so "
                    + "it can't sign in to it. If the account is yours, sign in with its other way in, or write to "
                    + "support from the Contact page."),
    LAST_WAY_IN(
            "last-way-in",
            HttpStatus.CONFLICT,
            "That's the last way in",
            "Removing it would leave no way to sign in. Add another way in first."),
    EMAIL_KEPT(
            "email-kept",
            HttpStatus.CONFLICT,
            "The email can be changed, not removed",
            "Receipts, invoices, security notices and account recovery go to the account's email, so it can be changed "
                    + "to another address but not removed."),
    PHONE_CODES_PAUSED(
            "phone-codes-paused",
            HttpStatus.SERVICE_UNAVAILABLE,
            "Phone sign-in is paused for now",
            "We've sent as many sign-in codes as we send in a day. Use Google or your email for now; `Retry-After` "
                    + "says when codes start again."),
    EMAIL_CODES_PAUSED(
            "email-codes-paused",
            HttpStatus.SERVICE_UNAVAILABLE,
            "Codes by email are paused for now",
            "We've sent as many sign-in codes by email as we send in a day. Sign in with your password or Google for now; "
                    + "`Retry-After` says when codes start again."),
    EMAIL_CODE_NOT_SENT(
            "email-code-not-sent",
            HttpStatus.SERVICE_UNAVAILABLE,
            "The code couldn't be sent",
            "The sign-in provider or the mail server didn't answer. Ask for a new code in a moment, or sign in another way."),
    EMAIL_CODE_WRONG(
            "email-code-wrong",
            HttpStatus.BAD_REQUEST,
            "That code isn't right",
            "Check the 6 digits in the newest email from us. A code takes five tries; the detail says how many are left."),
    EMAIL_CODE_ENDED(
            "email-code-ended",
            HttpStatus.GONE,
            "That code doesn't work any more",
            "A code works once, for 10 minutes and five tries, and a newer one replaces it. Send a new one."),
    ACCOUNT_HAS_HISTORY(
            "account-has-history",
            HttpStatus.CONFLICT,
            "Both accounts have been used",
            "The other account has money, sessions, laptops, payouts or an open report, so it can't be closed to move "
                    + "its email or number. Ask support; accounts with history are never merged by code."),
    SIGN_IN_PROOF_INVALID(
            "sign-in-proof-invalid",
            HttpStatus.BAD_REQUEST,
            "That sign-in can't be used",
            "The other account's sign-in is missing, expired, not recent, or is this same account. Sign in to it again "
                    + "and retry."),
    EXPORT_IN_PROGRESS(
            "export-in-progress",
            HttpStatus.CONFLICT,
            "An export is being made",
            "Your last export isn't ready yet. One is made at a time; it's emailed when it is."),
    EXPORT_TOO_SOON(
            "export-too-soon",
            HttpStatus.TOO_MANY_REQUESTS,
            "One export a day",
            "An export can be asked for once a day. `Retry-After` says when the next one can be."),
    DELETION_BLOCKED(
            "deletion-blocked",
            HttpStatus.CONFLICT,
            "The account can't be deleted yet",
            "Something has to end first. `blockers` lists each, with what to do."),
    DELETION_ALREADY_REQUESTED(
            "deletion-already-requested",
            HttpStatus.CONFLICT,
            "Deletion already asked for",
            "This account's deletion is already waiting for its email confirmation, or scheduled."),
    DELETION_LINK_INVALID(
            "deletion-link-invalid",
            HttpStatus.BAD_REQUEST,
            "That link doesn't work",
            "The link isn't one that can be used: it's wrong, used already or expired. The response never says which."),
    NO_DELETION_PENDING(
            "no-deletion-pending",
            HttpStatus.CONFLICT,
            "No deletion to cancel",
            "The account isn't waiting to be deleted, or its erasure has already begun."),
    MESSAGE_LOOKS_AUTOMATED(
            "message-looks-automated",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "That looked automated",
            "The message was sent faster than a person writes, or a field people don't see was filled. Wait a moment, "
                    + "then send it again."),
    TOO_MANY_ATTEMPTS(
            "too-many-attempts",
            HttpStatus.TOO_MANY_REQUESTS,
            "Too many attempts",
            "Too many invite codes were tried in the last hour. Wait, then try again."),
    BROWSER_SIGN_IN_REQUIRED(
            "browser-sign-in-required",
            HttpStatus.FORBIDDEN,
            "Sign in with a browser for this",
            "No API key, whatever its scopes, can make keys or approve a CLI sign-in; change the account, its ways of "
                    + "signing in, its secrets or its notification choices; accept terms; add, remove or price a "
                    + "laptop; add credit or ask for it back; or reach payout details or the account's exported data. "
                    + "Do it in the web app, signed in."),
    API_KEY_READ_ONLY(
            "api-key-read-only",
            HttpStatus.FORBIDDEN,
            "This key can only read",
            "A read key can only make GET requests (and revoke itself). Use a full key to change anything."),
    API_KEY_SCOPE(
            "api-key-scope",
            HttpStatus.FORBIDDEN,
            "This key wasn't made for that",
            "The key doesn't have the scope this call needs, which `detail` names. Make a key that has it on Account."),
    KEY_LIMIT_REACHED(
            "key-limit-reached",
            HttpStatus.CONFLICT,
            "Over this key's monthly limit",
            "The booking could cost more than the key has left of its monthly limit. A session that hasn't settled counts "
                    + "as the most it may cost. Book with a lower maximum spend, or with another key."),
    ACCESS_DENIED("access-denied", HttpStatus.FORBIDDEN, "Access denied", "The caller may not do this."),
    NOT_FOUND(
            "not-found",
            HttpStatus.NOT_FOUND,
            "Not found",
            "There's nothing at this address, or it belongs to someone else."),
    METHOD_NOT_ALLOWED(
            "method-not-allowed",
            HttpStatus.METHOD_NOT_ALLOWED,
            "Method not allowed",
            "This address doesn't take that HTTP method."),
    NOT_ACCEPTABLE(
            "not-acceptable",
            HttpStatus.NOT_ACCEPTABLE,
            "Not acceptable",
            "The response can't be given in any media type the request's Accept header allows."),
    UNSUPPORTED_MEDIA_TYPE(
            "unsupported-media-type",
            HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "Unsupported media type",
            "The body's Content-Type isn't one this address takes; send application/json."),

    NOTIFICATION_LOCKED(
            "notification-locked",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "That notification can't be turned off",
            "Messages about money and safety are always on, by email and in the app: stopped for credit or the "
                    + "spending cap, a host lost, a laptop offline, payouts and top-ups, and a new device signing in."),

    TOO_MANY_API_KEYS(
            "too-many-api-keys",
            HttpStatus.CONFLICT,
            "Too many API keys",
            "A person can have at most 20 keys that aren't revoked. Revoke one you no longer use first."),

    AUTHORIZATION_PENDING(
            "authorization-pending",
            HttpStatus.BAD_REQUEST,
            "Waiting for approval",
            "The CLI sign-in or host link hasn't been approved in the web app yet. Keep polling at the interval it "
                    + "gave (RFC 8628's authorization_pending)."),
    HOST_LINK_DENIED(
            "host-link-denied",
            HttpStatus.BAD_REQUEST,
            "Link denied",
            "The person who opened the link said it isn't their laptop, so it was denied. The agent should stop polling; "
                    + "link again from the app on the laptop if it was a mistake."),
    HOST_LINK_EXPIRED(
            "host-link-expired",
            HttpStatus.BAD_REQUEST,
            "Link expired or used",
            "The link has expired (links last 10 minutes), or its enrolment code was already handed out. Link again "
                    + "from the app on the laptop."),
    HOST_LINK_APPROVED(
            "host-link-approved",
            HttpStatus.CONFLICT,
            "Link already approved",
            "This laptop was already linked, so the link can't be denied. To take it back, remove it from Hosting."),
    CLI_LOGIN_EXPIRED(
            "cli-login-expired",
            HttpStatus.BAD_REQUEST,
            "CLI sign-in expired or used",
            "The CLI sign-in has expired, or its key was already handed out. Start a new one with idleo login "
                    + "(RFC 8628's expired_token)."),

    RATE_LIMITED(
            "rate-limited",
            HttpStatus.TOO_MANY_REQUESTS,
            "Too many requests",
            "More requests than the limit allows: 60 a minute for each person, counted once for a session's event "
                    + "stream and its logs. Retry-After says how many seconds to wait."),

    // Idempotency and versions.
    IDEMPOTENCY_KEY_INVALID(
            "idempotency-key-invalid",
            HttpStatus.BAD_REQUEST,
            "Idempotency-Key missing or invalid",
            "A create request needs an Idempotency-Key header: 1 to 255 visible ASCII characters, without spaces."),
    REQUEST_IN_PROGRESS(
            "request-in-progress",
            HttpStatus.CONFLICT,
            "Request still in progress",
            "A request with this Idempotency-Key is still being processed. Retry shortly with the same key."),
    SECRET_SHOWN_ONCE(
            "secret-shown-once",
            HttpStatus.CONFLICT,
            "Already created; its secret was shown once",
            "A request with this Idempotency-Key already created it, and its secret was shown only in that first "
                    + "answer. Revoke it (the detail names it) and create another."),
    IDEMPOTENCY_KEY_REUSED(
            "idempotency-key-reused",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Idempotency-Key used for another request",
            "This Idempotency-Key was already used with a different request body. Use a new key for a new request."),
    VERSION_REQUIRED(
            "version-required",
            HttpStatus.PRECONDITION_REQUIRED,
            "If-Match required",
            "A change needs If-Match with the ETag from the last read of the resource."),
    VERSION_STALE(
            "version-stale",
            HttpStatus.PRECONDITION_FAILED,
            "Changed since it was read",
            "The resource changed since the ETag in If-Match was read. Read it again and retry."),

    // Money and sessions.
    INSUFFICIENT_CREDIT(
            "insufficient-credit",
            HttpStatus.PAYMENT_REQUIRED,
            "Not enough credit",
            "The booking's hold (30 minutes at the maximum price, up to the maximum spend) is more than the available "
                    + "credit."),
    NO_GPU_FREE(
            "no-gpu-free",
            HttpStatus.CONFLICT,
            "No GPU is free",
            "The booking left out its price ceiling, so the server uses the highest price among the GPUs that fit "
                    + "right now, and none fits right now. Nothing was created; try again shortly, or set a ceiling."),
    GPU_GONE(
            "gpu-gone",
            HttpStatus.CONFLICT,
            "That GPU isn't free any more",
            "The GPU the booking picked was rented by someone else, paused by its owner or went offline since it was listed. "
                    + "Nothing was created and nothing was charged. `state` says which (`in-use`, `paused`, `offline`, or "
                    + "`unknown` when we can't tell just now), and `similar` lists up to 3 GPUs free now that could run the "
                    + "job: we never put one in its place unasked."),
    GPU_PRICE_CHANGED(
            "gpu-price-changed",
            HttpStatus.CONFLICT,
            "That GPU's price changed",
            "The GPU the booking picked isn't at the price in `gpuPricePerHour` any more. Nothing was created: `pricePerHour` "
                    + "is what it costs now, in `currency`; book again with it if that suits you."),
    GPU_CANNOT_RUN(
            "gpu-cannot-run",
            HttpStatus.CONFLICT,
            "That GPU can't run this job",
            "The GPU the booking picked lacks something the job needs. Nothing was created. `missing` says what "
                    + "(`gpu-memory`, `memory`, `disk` or `driver`), and `similar` lists up to 3 GPUs free now that could run "
                    + "it."),
    OWN_GPU(
            "own-gpu",
            HttpStatus.CONFLICT,
            "That's your own laptop",
            "The GPU the booking picked is on a laptop of the same account. Nobody rents their own: pick another."),
    RATES_CHANGED(
            "rates-changed",
            HttpStatus.CONFLICT,
            "Exchange rates changed",
            "The booking named the exchange rates it was quoted, and they aren't the current ones any more. Nothing was "
                    + "created: quote it again to see the new price."),
    COUNTRY_NOT_OPEN(
            "country-not-open",
            HttpStatus.FORBIDDEN,
            "Not open in your country yet",
            "IdleO isn't open for this in the account's country yet. Leave an email address at POST "
                    + "/v1/public/country-waitlist to be told when it is."),
    COUNTRY_CHANGE_REFUSED(
            "country-change-refused",
            HttpStatus.CONFLICT,
            "Your country can't be changed now",
            "The account holds money in its country's currency, or has a laptop listed there, so it stays in that country. "
                    + "The detail says which."),
    ACCOUNT_UNDER_REVIEW(
            "account-under-review",
            HttpStatus.CONFLICT,
            "We're checking your account",
            "Something about the account waits for a person here to look at it, and this can't be done meanwhile. Nothing is "
                    + "lost: it carries on once they have."),
    SESSION_NOT_CANCELLABLE(
            "session-not-cancellable",
            HttpStatus.CONFLICT,
            "Session can't be cancelled",
            "Only a session that hasn't run (REQUESTED, MATCHED or PROVISIONING) can be cancelled; stop a running one."),
    SESSION_NOT_RUNNING(
            "session-not-running",
            HttpStatus.CONFLICT,
            "Session isn't running",
            "Only a RUNNING session can be stopped: cancel one that hasn't started; one that has ended can't be "
                    + "stopped."),
    OUTPUTS_NOT_READY(
            "outputs-not-ready",
            HttpStatus.CONFLICT,
            "Outputs not ready",
            "Outputs can be downloaded once the session is COMPLETED or FAILED."),

    // Inputs, uploads and streams.
    INPUT_NOT_ACCEPTED(
            "input-not-accepted",
            HttpStatus.BAD_REQUEST,
            "Template takes no such input",
            "The input doesn't take this kind: an upload where it takes only a link, or a link where it takes only "
                    + "an upload."),
    SITE_NOT_ALLOWED(
            "site-not-allowed",
            HttpStatus.BAD_REQUEST,
            "That site can't be on the job's list",
            "A site added to what the job reaches isn't one it may be given (ADR 0081): an address, a name no public "
                    + "site has, a wildcard deeper than one level or over a whole public suffix, more than 10 sites, or "
                    + "any site with no internet. The detail and the field say which."),
    TOKEN_IN_PARAMETER(
            "token-in-parameter",
            HttpStatus.BAD_REQUEST,
            "That looks like a token",
            "A parameter or the command holds what looks like a token (Hugging Face, GitHub, AWS, OpenAI and others). "
                    + "Parameters are kept and shown with the session. Take it out, save it on Account, Secrets, and name "
                    + "it in the booking's `secrets`."),
    SECRETS_UNAVAILABLE(
            "secrets-unavailable",
            HttpStatus.SERVICE_UNAVAILABLE,
            "Secrets can't be saved yet",
            "Saving secrets isn't switched on here yet. Nothing was kept."),
    TOO_MANY_SECRETS(
            "too-many-secrets",
            HttpStatus.CONFLICT,
            "Too many secrets",
            "The account keeps as many secrets as it may. Delete one that's no longer used."),
    SECRET_IN_USE(
            "secret-in-use",
            HttpStatus.CONFLICT,
            "A session is using this secret",
            "A session that hasn't ended names this secret. Stop the session first; to stop the token itself at once, revoke "
                    + "it where it was made."),
    INPUT_NOT_USABLE(
            "input-not-usable",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "That isn't what this input needs",
            "The upload is ready, but its files aren't what the template needs for this input (a folder without "
                    + "config.json for a model, a file of the wrong kind), or a zip that can't be read. The detail says "
                    + "what to upload instead."),
    INPUT_REQUIRED(
            "input-required",
            HttpStatus.BAD_REQUEST,
            "Input required",
            "An input the template needs is missing: give it an upload or a link."),
    INPUT_TOO_LARGE(
            "input-too-large", HttpStatus.BAD_REQUEST, "Input too large", "The upload is larger than the input takes."),
    UPLOAD_NOT_READY(
            "upload-not-ready",
            HttpStatus.CONFLICT,
            "Upload not ready",
            "The upload can't be used as an input until it's ready, and can't be completed or get fresh part links "
                    + "once it's no longer pending: it may have failed, expired or been deleted."),
    UPLOAD_PARTS_INVALID(
            "upload-parts-invalid",
            HttpStatus.BAD_REQUEST,
            "Upload parts don't make the file",
            "A part is missing or its ETag doesn't match what storage holds, or the finished file isn't the size the "
                    + "upload declared; a wrong size fails the upload."),
    UPLOAD_IN_USE(
            "upload-in-use",
            HttpStatus.CONFLICT,
            "Upload in use",
            "A session that hasn't ended uses this upload as an input; delete it once the session ends."),
    UPLOAD_QUOTA_EXCEEDED(
            "upload-quota-exceeded",
            HttpStatus.CONFLICT,
            "Upload quota reached",
            "Pending and ready uploads together would be more than the per-renter quota; delete some first."),
    STORAGE_FULL(
            "storage-full",
            HttpStatus.CONFLICT,
            "Storage is full",
            "Our file storage takes no new upload or session just now, whoever asks; the detail says when it will. Only "
                    + "a development stack on a free storage plan answers this."),
    TOO_MANY_NEW_SESSIONS(
            "too-many-new-sessions",
            HttpStatus.TOO_MANY_REQUESTS,
            "Too many new sessions",
            "More sessions booked in the last hour than the limit: 10, or 2 for an account less than a day old. "
                    + "Retry-After says when the next one may be booked."),
    TOO_MANY_SESSIONS(
            "too-many-sessions",
            HttpStatus.CONFLICT,
            "Too many sessions at once",
            "A person may have at most 3 sessions that haven't ended. Wait for one to finish, or stop one."),
    TOO_MANY_STREAMS(
            "too-many-streams",
            HttpStatus.TOO_MANY_REQUESTS,
            "Too many open streams",
            "This renter already has the most event streams open at once; close one first."),

    // Payments (ADR 0039).
    PAYMENTS_UNAVAILABLE(
            "payments-unavailable",
            HttpStatus.SERVICE_UNAVAILABLE,
            "Payments unavailable",
            "Top-ups can't be taken just now: payments aren't set up here, or Razorpay can't be reached. No money "
                    + "moved. Try again later."),
    TOP_UP_OUT_OF_LIMITS(
            "top-up-out-of-limits",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Top-up outside the limits",
            "The amount is below the smallest top-up or above the largest, or it would take today's top-ups or the "
                    + "bought credit you hold past their limits. The detail says which, and by how much."),
    TOO_MANY_FAILED_PAYMENTS(
            "too-many-failed-payments",
            HttpStatus.TOO_MANY_REQUESTS,
            "Too many failed payments",
            "More than 5 payments failed in the last hour, so top-ups are paused for an hour. Retry-After says when "
                    + "the next one may be tried."),
    PAYMENT_NOT_VERIFIED(
            "payment-not-verified",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Payment not verified",
            "The payment's signature doesn't check out, or Razorpay says the payment isn't a captured one for this "
                    + "top-up's order, amount and currency. No credit was added for it."),

    REFUND_ALREADY_REQUESTED(
            "refund-already-requested",
            HttpStatus.CONFLICT,
            "A refund is already on its way",
            "One refund of bought credit at a time: the last one is still waiting for us or for your bank."),
    NOTHING_TO_REFUND(
            "nothing-to-refund",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "No bought credit to refund",
            "Only credit you bought can go back, and only to where you paid from; free credit can't be paid out."),
    BILLING_DETAILS_REQUIRED(
            "billing-details-required",
            HttpStatus.CONFLICT,
            "Billing details needed",
            "Before your first top-up, say which state you're in (and, for a business invoice, your GSTIN): it "
                    + "decides the GST on your invoice."),
    PAN_REQUIRED(
            "pan-required",
            HttpStatus.CONFLICT,
            "Verified PAN needed",
            "You've bought more credit this financial year than can be bought without a PAN. Give your PAN in Payout "
                    + "details and buy more once it's verified."),

    // Renters' own images (ADR 0042).
    VERIFIED_PAN_REQUIRED(
            "verified-pan-required",
            HttpStatus.FORBIDDEN,
            "Verify your PAN to use your own image",
            "Your own container images are for renters with a verified PAN. Give yours in Payout details; once it's "
                    + "verified you can check and run your own image."),
    IMAGE_NOT_READY(
            "image-not-ready",
            HttpStatus.CONFLICT,
            "Image not checked yet",
            "The image can't be booked until its check has completed: it's still being checked, the check didn't "
                    + "finish (check it again), or a private image's token was deleted after 30 days unused."),
    IMAGE_BLOCKED(
            "image-blocked",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Image blocked",
            "The image didn't pass its check, or was blocked since: the detail says why. It can't run on IdleO."),

    // Payouts (ADR 0040).
    PAYOUTS_UNAVAILABLE(
            "payouts-unavailable",
            HttpStatus.SERVICE_UNAVAILABLE,
            "Payouts unavailable",
            "UPI IDs can't be checked just now: payouts aren't set up here, or RazorpayX can't be reached. Nothing "
                    + "changed. Try again later."),
    PAN_NOT_VERIFIED(
            "pan-not-verified",
            HttpStatus.CONFLICT,
            "PAN not verified yet",
            "A UPI ID is checked against the name on your PAN, so your PAN has to be verified first."),
    PAN_ALREADY_VERIFIED(
            "pan-already-verified",
            HttpStatus.CONFLICT,
            "PAN already verified",
            "Your PAN is verified. To change it, write to us from Help."),
    TOO_MANY_UPI_CHECKS(
            "too-many-upi-checks",
            HttpStatus.TOO_MANY_REQUESTS,
            "Too many UPI ID checks",
            "Each check asks your bank, so a few a day are allowed. Retry-After says when the next may be made."),
    UPI_CHECK_NOT_USABLE(
            "upi-check-not-usable",
            HttpStatus.CONFLICT,
            "That check can't be used",
            "Only the latest check of an active UPI ID, made in the last hour, can become where payouts go. Check the "
                    + "UPI ID again."),
    PAYOUT_IN_PROGRESS(
            "payout-in-progress",
            HttpStatus.CONFLICT,
            "A payout is on its way",
            "A payout to your UPI ID hasn't finished yet. Wait for it to arrive or come back first."),

    // Hosts.
    HOST_BUSY(
            "host-busy",
            HttpStatus.CONFLICT,
            "The host is running a session",
            "A host can't be removed while it has a session that hasn't ended. Pause it so it takes no new work, "
                    + "and remove it when the session is over."),
    HOST_REMOVED(
            "host-removed",
            HttpStatus.GONE,
            "The host was removed",
            "This host was removed and never comes back; add the laptop again to rent it out."),
    HOST_NO_GPU(
            "host-no-gpu",
            HttpStatus.CONFLICT,
            "The host hasn't reported a GPU",
            "A price can only be suggested once the host's agent has connected and reported its GPU."),
    HOST_OFFLINE(
            "host-offline",
            HttpStatus.CONFLICT,
            "The host isn't connected",
            "This laptop isn't connected right now. Open IdleO on it, then try again."),
    SELF_TEST_RUNNING(
            "self-test-running",
            HttpStatus.CONFLICT,
            "A self-test is already running",
            "This laptop is already running a self-test. Wait for it to finish."),
    SELF_TEST_LIMIT(
            "self-test-limit",
            HttpStatus.TOO_MANY_REQUESTS,
            "Too many self-tests today",
            "This laptop has run its self-test 6 times in the last 24 hours. Try again later."),
    PAUSE_TOO_LONG(
            "pause-too-long",
            HttpStatus.BAD_REQUEST,
            "The pause is too long",
            "A pause with an end must end within 7 days from now. Pause until you resume it for longer."),

    // The Windows app (ADR 0034).
    NO_AGENT_RELEASE(
            "no-agent-release",
            HttpStatus.NOT_FOUND,
            "No release yet",
            "The Windows app hasn't been released yet, so there's nothing to download. Try again later."),
    INSTALL_EVENTS_FULL(
            "install-events-full",
            HttpStatus.UNPROCESSABLE_CONTENT,
            "Too many events for this install",
            "One install can send at most 200 events in all. Nothing from this request was kept."),
    REQUEST_TOO_LARGE(
            "request-too-large",
            HttpStatus.CONTENT_TOO_LARGE,
            "The request is too large",
            "The body is bigger than this call accepts. Send less at once."),

    // Ratings and reports (ADR 0028).
    SESSION_NOT_RATEABLE(
            "session-not-rateable",
            HttpStatus.CONFLICT,
            "This session can't be rated",
            "Only a session that ran for at least a minute can be rated."),
    RATING_CLOSED(
            "rating-closed",
            HttpStatus.CONFLICT,
            "Too late to rate this session",
            "A session can be rated within 7 days of ending, and its rating changed within 7 days of being given."),
    REPORT_WINDOW_CLOSED(
            "report-window-closed",
            HttpStatus.CONFLICT,
            "Too late to report this session",
            "A problem with a session can be reported within 7 days of it ending."),
    REPORT_ALREADY_OPEN(
            "report-already-open",
            HttpStatus.CONFLICT,
            "This session already has an open report",
            "A session has one report, and this one is open: we'll reply to it."),
    REPORT_ALREADY_MADE(
            "report-already-made",
            HttpStatus.CONFLICT,
            "This session has already been reported",
            "A session can be reported once. Its report was resolved, and what we decided is in Account, Reports."),

    // The admin console (ADR 0027).
    ADMIN_CODE_INVALID(
            "admin-code-invalid",
            HttpStatus.BAD_REQUEST,
            "Code not accepted",
            "The authenticator code or recovery code is wrong, or was already used. The fifth wrong code in 15 "
                    + "minutes locks admin access until an operator grants it again."),
    SECOND_FACTOR_EXISTS(
            "second-factor-exists",
            HttpStatus.CONFLICT,
            "Second factor already set up",
            "The admin's authenticator is already set up, and its secret is never shown again. Sign in with a code "
                    + "from it, or a recovery code."),
    SECOND_FACTOR_MISSING(
            "second-factor-missing",
            HttpStatus.CONFLICT,
            "Second factor not set up",
            "Set up the authenticator first: ask for a secret, then confirm it with a code from the app."),
    ADMIN_PERMISSION_REQUIRED(
            "admin-permission-required",
            HttpStatus.FORBIDDEN,
            "You don't have the permission for this",
            "The admin's roles don't include what this needs. `permission` names it; an Owner can grant a role that "
                    + "has it."),
    STEP_UP_REQUIRED(
            "step-up-required",
            HttpStatus.FORBIDDEN,
            "Confirm it's you",
            "This action needs a passkey or a code given in the last five minutes. Give one, then send the same "
                    + "request again with the same Idempotency-Key."),
    PASSKEY_NOT_ACCEPTED(
            "passkey-not-accepted",
            HttpStatus.BAD_REQUEST,
            "Passkey not accepted",
            "The passkey didn't check out, or its challenge is used or too old. Try again; a wrong one counts as a wrong "
                    + "code."),
    ACTION_REFUSED(
            "action-refused",
            HttpStatus.CONFLICT,
            "Action refused",
            "An admin action was refused and nothing changed. The detail says why: a host without a valid "
                    + "certificate, say, or a reversal the wallet's available credit can't cover."),

    // Switches (ADR 0056).
    PAUSED(
            "paused",
            HttpStatus.SERVICE_UNAVAILABLE,
            "Paused",
            "We've paused this part of IdleO for a while, such as new bookings or top-ups. `flag` names what's paused and"
                    + " the detail says when we expect it back; Retry-After says when to try again. Running sessions"
                    + " carry on."),
    MAINTENANCE(
            "maintenance",
            HttpStatus.SERVICE_UNAVAILABLE,
            "Down for maintenance",
            "IdleO is read-only while we do maintenance: you can look at everything, but changes wait. The detail says"
                    + " when we expect to finish; Retry-After says when to try again. Running sessions carry on."),

    // Server.
    STORAGE_UNAVAILABLE(
            "storage-unavailable",
            HttpStatus.SERVICE_UNAVAILABLE,
            "Storage unavailable",
            "Our file storage can't be reached just now, so uploads, outputs and logs can't be read or written. "
                    + "Sessions keep running. Retry-After says when to try again."),
    INTERNAL_ERROR(
            "internal-error",
            HttpStatus.INTERNAL_SERVER_ERROR,
            "Internal error",
            "Something failed on our side. Nothing about it is in the response; it's logged for us.");

    /** Where {@code type} points: {@code /problems/<slug>}, relative so the domain can be chosen later. */
    public static final String TYPE_PREFIX = "/problems/";

    private final String slug;
    private final HttpStatus status;
    private final String title;
    private final String when;

    Problem(String slug, HttpStatus status, String title, String when) {
        this.slug = slug;
        this.status = status;
        this.title = title;
        this.when = when;
    }

    public String slug() {
        return slug;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }

    /** When it happens, for the published list. */
    public String when() {
        return when;
    }

    public URI type() {
        return URI.create(TYPE_PREFIX + slug);
    }
}
