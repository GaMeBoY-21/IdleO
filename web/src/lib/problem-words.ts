import type { ProblemSlug } from "./problems";

/**
 * What the renter reads for each problem type the API can return (docs/api/problems.md, ADR 0019), in
 * web/DESIGN.md's voice: what happened, then what to do. The type check fails if the API gains a type without words
 * here, and a test checks it against api/problems.json. Views branch on the type, never on the API's English.
 */
export const PROBLEM_MESSAGES: Record<ProblemSlug, string> = {
  "validation-failed": "Some details need fixing. Check the fields marked below.",
  "malformed-request": "That request couldn't be read. Reload the page and try again.",
  unauthenticated: "Your sign-in has expired. Sign in again to carry on.",
  "account-suspended":
    "Your account is suspended, so nothing can be rented. Contact us to have it reinstated.",
  "email-not-verified":
    "Your email address isn't verified yet. Sign in with a code sent to it, then try again.",
  "access-denied": "This account can't do that.",
  "terms-not-accepted": "Accept the Terms and the privacy notice first, then try again.",
  "browser-sign-in-required": "Do this in the web app, signed in: an API key can't.",
  "api-key-read-only": "This API key can only read. Use a full key, or the web app.",
  "api-key-scope": "This API key isn't allowed to do that. Use one that is, or the web app.",
  "key-limit-reached":
    "This could cost more than the API key has left of its monthly limit. Lower the budget, or use another key.",
  "token-in-parameter":
    "That looks like it holds a token, and what you type here is kept and shown with the session. Take it out, save it in Secrets, then choose it under Advanced.",
  "secrets-unavailable":
    "Secrets can't be saved or used just now. Try again later, or run the job without one.",
  "too-many-secrets": "You have 20 secrets, the most an account keeps. Remove one you no longer use.",
  "secret-in-use": "A session that hasn't ended uses this secret. Remove it once the session is over.",
  "too-many-api-keys": "You have 20 API keys. Revoke one you no longer use, then create this one.",
  "invite-required": "Enter your invite code to get started.",
  "side-not-unlocked":
    "This side of your account isn't open yet. Enter an invite code for it, then try again.",
  "invite-invalid":
    "That code can't be used: it may be mistyped, used already, or expired. Check it, or ask the person who invited you for a new one.",
  "fresh-sign-in-required": "For your safety, sign out and sign in again, then try this within 10 minutes.",
  "number-check-required":
    "This number hasn't signed in for a while, so it may have a new owner. Continue with a code sent to your email.",
  "email-required": "Add your email address in Account first: receipts and payout notices go there.",
  "account-check-required":
    "We're checking this account after a sign-in with an old phone number. Write to us from Help to finish.",
  "number-refused":
    "This number can't sign in to that account any more. If the account is yours, use its other way in.",
  "last-way-in": "That's your only way to sign in. Add another one first, then remove this one.",
  "email-kept": "Your email address can be changed, not removed: receipts and notices go there.",
  "email-codes-paused":
    "We've sent all the sign-in codes we can today. Use your password or Google; codes are back tomorrow.",
  "email-code-not-sent": "We couldn't send the code just now. Try again in a moment, or use Google.",
  "email-code-wrong": "That code isn't right. Check the email and try again.",
  "email-code-ended": "That code doesn't work any more. Send a new one.",
  "phone-codes-paused": "We can't send phone codes just now. Use Google or email for now.",
  "account-has-history":
    "Both accounts have been used, so we can't join them. Write to us from Help and we'll sort it out.",
  "sign-in-proof-invalid": "That sign-in didn't work for this. Sign in to the other account again and retry.",
  "export-in-progress": "Your file is still being made. We'll email you when it's ready.",
  "export-too-soon": "You can make one file a day. Try again tomorrow.",
  "deletion-blocked": "Your account can't be deleted yet. The list below says what has to end first.",
  "deletion-already-requested":
    "You've already asked to delete your account. Check your email to confirm it.",
  "deletion-link-invalid":
    "That link doesn't work: it was used already, it's more than a day old, or it's not the latest. Ask again.",
  "no-deletion-pending": "Your account isn't waiting to be deleted, so there's nothing to cancel.",
  "message-looks-automated": "That was sent faster than a person writes. Wait a moment, then send it again.",
  "notices-changed":
    "The Terms or privacy notice changed while you were reading. Reload to see the new ones.",
  "age-not-confirmed": "Confirm that you're 18 or older to carry on.",
  "username-required": "Choose a username to carry on.",
  "username-taken": "That username is taken. Try another, or one of the free ones shown.",
  "username-reserved": "That name is kept for IdleO. Try another.",
  "message-holds-contact-details":
    "Contact details and payments stay on IdleO. Take out the number, address or payment details and send it again.",
  "messages-blocked": "Messages can't be sent in this conversation while it's blocked.",
  "messages-restricted": "Your messages are restricted for now. You can still read them.",
  "too-many-messages": "You're sending quickly. Wait a minute, then send it.",
  "username-invalid":
    "Use 3 to 20 letters, digits, dots and underscores, starting with a letter, with no contact details in it.",
  "username-change-too-soon": "You can change your username once every 30 days.",
  "too-many-attempts": "Too many codes were tried. Wait an hour, then try again.",
  "notification-locked":
    "Messages about your money and your safety always stay on, so they can't be turned off.",
  "not-found": "We couldn't find that. It may have been removed, or the link is wrong.",
  "method-not-allowed": "That request isn't one we accept. Reload the page and try again.",
  "not-acceptable": "That request isn't one we accept. Reload the page and try again.",
  "unsupported-media-type": "That request isn't one we accept. Reload the page and try again.",
  "secret-shown-once":
    "That key was already created, and it's shown only once. Revoke it in the list, then create another.",
  "authorization-pending": "Waiting for you to approve the sign-in in the web app.",
  "cli-login-expired": "That sign-in link has expired or was already used. Run idleo login again.",
  "host-link-denied": "That link was turned down. Start again from the app on your laptop.",
  "host-link-expired": "That link has expired. Start again from the app on your laptop.",
  "host-link-approved": "That laptop is already linked. To take it back, remove it from Hosting.",
  "rate-limited": "That's a lot of requests at once. Wait a moment, then try again.",
  "idempotency-key-invalid": "That request couldn't be sent safely. Reload the page and try again.",
  "request-in-progress": "We're still working on your last request. Wait a moment, then try again.",
  "idempotency-key-reused":
    "That repeats an earlier request with different details. Review it, then try again.",
  "version-required": "This changed since you opened it. Reload to see the latest, then try again.",
  "version-stale": "This changed since you opened it. Reload to see the latest, then try again.",
  "insufficient-credit": "You don't have enough credit to hold for this. Choose a lower budget.",
  "no-gpu-free": "No GPU is free right now. Try again in a minute; nothing was charged.",
  "gpu-gone": "That GPU isn't free any more. Nothing was charged: pick another.",
  "gpu-price-changed": "That GPU's price has just changed. Check the new price, then rent it.",
  "gpu-cannot-run": "That laptop can't run this job. Pick another GPU, or change what you run.",
  "own-gpu": "That's your own laptop, and you can't rent it. Pick another GPU.",
  "rates-changed": "Exchange rates changed since you saw this price. Check the new price, then rent.",
  "country-not-open": "IdleO isn't open in your country yet.",
  "country-change-refused": "Your country can't be changed now: your account has money or a laptop there.",
  "account-under-review": "We're checking something about your account. This carries on once we have.",
  "session-not-cancellable": "This session has already started, so it can't be cancelled. Stop it instead.",
  "session-not-running": "This session isn't running any more, so there's nothing to stop.",
  "outputs-not-ready": "The outputs aren't ready yet. You can download them once the session ends.",
  "input-not-accepted":
    "This template doesn't take that kind of input. Choose the other kind, or leave it out.",
  "input-required":
    "This needs every input marked as needed. Upload it, pick it from My files, or give a link.",
  "site-not-allowed": "That site can't be on the job's list. The words under the field say why.",
  "input-not-usable":
    "That isn't what this input needs. The words under the field say what to upload instead.",
  "input-too-large": "That's larger than this input takes. Choose a smaller one.",
  "upload-not-ready":
    "That upload isn't finished, or has expired. Wait for it to finish, or upload it again.",
  "upload-parts-invalid": "Your files didn't arrive complete. Upload them again.",
  "upload-in-use": "A session that hasn't ended uses this upload. You can delete it once the session ends.",
  "upload-quota-exceeded":
    "Your uploads are using all their space. Delete ones you no longer need in My files, then try again.",
  "storage-full":
    "Test storage is full, so no new files or sessions just now. Files are cleared after 7 days; delete some in My files to make room.",
  "too-many-new-sessions":
    "You've started the most sessions allowed in an hour. Try again a little later; nothing was charged.",
  "too-many-sessions":
    "You have 3 sessions that haven't ended, the most at once. Wait for one to finish, or stop one.",
  "too-many-streams":
    "Too many sessions are open live in your other tabs. Close some; this page checks every few seconds meanwhile.",
  "host-busy":
    "This laptop is running a session, so that waits until it ends. To remove a laptop, pause it first so it takes no new work.",
  "host-offline": "This laptop isn't connected right now. Open IdleO on it, then try again.",
  "self-test-running": "A self-test is already running on this laptop. Wait for it to finish.",
  "self-test-limit": "This laptop has run its self-test 6 times in the last 24 hours. Try again later.",
  "host-removed": "This laptop was removed. Add it again to rent it out.",
  "host-no-gpu": "This laptop hasn't reported its GPU yet. Wait for it to connect, then try again.",
  "pause-too-long": "A pause can last 7 days at most. Choose a shorter one, or pause until you resume.",
  "no-agent-release": "The Windows app isn't out yet. Check back soon.",
  "install-events-full": "This install has already sent all it can. Nothing more is needed.",
  "request-too-large": "That was too much to send at once. Try again with less.",
  "session-not-rateable": "Only a session that ran for at least a minute can be rated.",
  "rating-closed": "It's too late to rate this session or change its rating: each closes after 7 days.",
  "report-window-closed": "Problems can be reported within 7 days of a session ending.",
  "report-already-open": "You've already reported this session. We'll reply within 2 days.",
  "report-already-made": "You've already reported this session, and we've replied. See Account, Reports.",
  "admin-code-invalid":
    "That code isn't right, or was already used. Five wrong codes in 15 minutes lock admin access.",
  "second-factor-exists": "Your authenticator is already set up. Sign in with a code from it.",
  "second-factor-missing": "Set up your authenticator first, then sign in with a code from it.",
  "admin-permission-required": "Your roles don't include what this needs. The reason names the permission.",
  "step-up-required": "Confirm it's you: this needs a passkey or a code from the last five minutes.",
  "passkey-not-accepted": "That passkey wasn't accepted. Try again, or use a code.",
  "action-refused": "That was refused, and nothing changed. The reason is shown below.",
  "payments-unavailable": "Payments can't be taken just now. No money moved; try again in a little while.",
  "top-up-out-of-limits": "That amount is outside what you can add. The amount field says what you can.",
  "too-many-failed-payments":
    "Several payments failed in the last hour, so adding credit is paused for an hour.",
  "payment-not-verified":
    "We couldn't confirm that payment, so no credit was added. If money left your account, write to us.",
  "refund-already-requested": "Your last refund is still on its way. You can ask again once it's done.",
  "nothing-to-refund":
    "Only credit you bought can go back, to where you paid from. Free credit can't be paid out.",
  "billing-details-required": "Choose your state first: it decides the GST on your invoice.",
  "pan-required":
    "You've bought a lot of credit this year: give your PAN in Hosting, Payout details, then buy more once it's verified.",
  "verified-pan-required":
    "Your own images are for renters with a verified PAN. Give yours in Hosting, Payout details, then check your image.",
  "image-not-ready": "Your image's check hasn't finished, so it can't be used yet.",
  "image-blocked": "Your image didn't pass its check, so it can't run here. My images says why.",
  "payouts-unavailable": "Payouts can't be set up just now. Nothing changed; try again in a little while.",
  "pan-not-verified": "Your PAN has to be verified first: a UPI ID is checked against the name on it.",
  "pan-already-verified": "Your PAN is verified already. To change it, write to us from Help.",
  "too-many-upi-checks": "That's a lot of checks today: each one asks your bank. Try again tomorrow.",
  "upi-check-not-usable": "That check can't be used any more. Check the UPI ID again.",
  "payout-in-progress": "A payout is on its way to you. Wait for it to arrive first.",
  paused:
    "We've paused this part of IdleO for a while. The banner at the top says when we expect it back; your running sessions carry on.",
  maintenance:
    "IdleO is read-only while we do maintenance. You can look at everything; try changes again once we're done. Your running sessions carry on.",
  "storage-unavailable":
    "Our file storage can't be reached just now, so files can't be uploaded or read. Your sessions keep running. Try again in a minute.",
  "internal-error": "Something went wrong on our side. Try again in a moment.",
};
