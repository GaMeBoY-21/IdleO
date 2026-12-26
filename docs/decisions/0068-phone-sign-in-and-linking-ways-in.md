# 0068. Phone sign-in and linking ways in

- **Status:** Accepted
- **Date:** 2026-12-10
- **Changes:** [ADR 0009](0009-identity-managed-provider.md): a code texted to a phone is a third way in, and one account holds every way in
- **Changed by:** [ADR 0084](0084-passwords-and-codes-by-email.md): an email is proved by a code we send, not a link, and a password never clears a number check

Sources:
- ADR 0009, ADR 0018, ADR 0024, ADR 0037, ADR 0051, ADR 0062, ADR 0066, ADR 0067
- Identity Platform pricing (SMS by country): https://cloud.google.com/identity-platform/pricing
- SMS region policy: https://docs.cloud.google.com/identity-platform/docs/admin/sms-regions
- reCAPTCHA SMS defense: https://docs.cloud.google.com/identity-platform/docs/recaptcha-tfp
- Phone sign-in on the web, and fictional test numbers: https://firebase.google.com/docs/auth/web/phone-auth
- Linking ways in to one account: https://firebase.google.com/docs/auth/web/account-linking
- ID token claims (`firebase.sign_in_provider`, `firebase.identities`, `phone_number`, `auth_time`): https://firebase.google.com/docs/auth/admin/verify-id-tokens

## Context

Many renters and hosts in India sign in on a phone and would rather type a texted code than open a mailbox. ADR 0009 gave
us Google and an email link, through Identity Platform. Adding a phone raises questions those two didn't: an SMS costs
money (India: US$0.07 a text past a project's first ten a day, Google's pricing page above), texts can be pumped by bots at
our cost, Indian numbers are recycled to new owners after months unused, and one person may now reach IdleO three ways.
Two accounts for one person would split their credit, history and payouts. Money needs an email (receipts, payout
notices, ADR 0040), which a phone-only account doesn't have.

Sign-in must also get stronger without more steps for an ordinary sign-in: signing out everywhere (ADR 0062) has to reach
every way in, and changing a way in is exactly what someone who stole a session would do.

## Decision

**Ways in.** Google, an email link and a phone code, all Identity Platform's: the Firebase SDK stays inside `web/src/auth/`
and the control plane has none. The control plane accepts a token only from those providers
(`firebase.sign_in_provider` in `google.com`, `password` (the email link), `phone`; `WaysIn.PROVIDERS`); anything else
(anonymous, a custom token, a provider switched on by mistake) is refused like a bad token, keeping the 60-second skew
and the audience per issuer. Phone sign-in is on the renter app and the host site; adding, changing and removing a way in
are on the renter app only, and the host site lists a host's ways in and links to the renter app's Account to change
them. Firebase's phone code shares a module with the rest of its sign-in, so a site that offers it carries about 1 KB
more (gzipped) on its first load even with the phone form and the code loaded only when picked: the host site's
signed-in home went from 149.9 KB to 150.8 KB, so the product owner raised its budget to 151.5 KB on Dec 10, for phone
sign-in only (web/README.md). Linking too would make it 151.7 KB. The admin site never offers phone sign-in, and the
console refuses a session started from one.

**Numbers.** E.164, from the token's `phone_number` only, never a request body. The phone form lists only open countries
that have a calling code (`markets.markets.calling_code`), the visitor's own first when it's open.

**A first sign-in** needs a verified email or a number the provider proved (`sign_in_provider = phone` and a
`phone_number`). A phone-only account can't add credit or set up payouts until it adds and verifies an email
(`AccountReadiness`, 403 `email-required`).

**One account, every way in.** Linking is the provider's own (`linkWithPopup`, `linkWithPhoneNumber`, an email link's
credential), so one `sub` holds every way in, and only by proving the new way during the session: Google by signing in to
it (a Gmail address is added that way), another address by its link, a number by its code; never by typing an address.
The account follows the newest token (`WayInFollower`, read from `firebase.identities`, ignoring a token issued before the
last one read): each way added, removed or changed goes in the security log and the person is told (`ways-in-changed`,
locked on).

**Removing or changing a way in** needs a fresh sign-in (`FreshSignIn`, or a passkey proof), which gives a five-minute
permit (`POST /v1/me/ways-in/{way}/permits`). The change the next token shows spends it and signs out every other device;
one nobody asked for here (made straight at the provider) signs out every device. The last way in can't go
(`last-way-in`); the email can be changed, not removed (`email-kept`).

**A way in that's another account's** is never merged. If that account is empty (nothing stops its deletion and no module
has a history of it: bought credit, a laptop, payout details or payouts), the person proves it by signing in to it aside,
and it's closed now by the deletion's own erasure without the waiting period, its provider account with it; then the way
in links here (`POST /v1/me/account-moves`). If it has a history: 409 `account-has-history`, and support decides.

**SMS abuse.** The project's SMS region policy allows only open countries. reCAPTCHA SMS defense is on ENFORCE, and the web
app passes no fallback verifier, so a project without it refuses rather than sending unchecked. Before the provider is
asked, `POST /v1/public/phone-codes` counts codes in PostgreSQL per number (3 an hour), device (5) and address (10), and
all of them in a day (200, UTC; `limits.phone-codes-*`, production refuses more): past the day's cap it answers 503
`phone-codes-paused`, the page says to use Google or email, and `PhoneCodesCapReached` pages. Numbers, devices and
addresses are kept only as HMAC hashes, for two days.

**Sign out everywhere** is one per-user `tokens_valid_after`, checked on every request against the token's `auth_time`.
The button sets it, and so do a change of a way in, a suspension or a ban, and an admin's "end all sessions".

**Recycled numbers.** A phone sign-in to an account none of whose ways in or API keys were used for 90 days
(`identity.phone.recheck-unused-for`): with a verified email, the account asks for one email sign-in first (403
`number-check-required`); without one, it lets the person in but holds top-ups, payouts and changes to ways in
(`account-check-required`) until support decides, from the console's number checks queue (a `WorkQueue` on
`AdminListing`, due within two days). Support asks the person what only the owner would know, then clears the check, or
refuses the number: every sign-in ends, the API keys made since the check began are revoked, the number comes off the
account, and a phone sign-in to the account is refused (403 `number-refused`) until support clears it; its other ways in
still sign in. Each decision is audited and in the security log.

*Amended 2026-12-19, after the bug hunt:* the number's new holder holds the provider's account too, and stays signed in
there after we sign them out, so they could link their own Google account to it or change its email, and our server
finds an account by the provider's user whatever way in a token used. So the check is closed at the provider as well:

- As a check starts, the account is locked down at the provider through its admin API (`ProviderAccounts.lockDown`,
  after the check's transaction, retried until it's done): every way in linked there since the account was last used
  comes off, and every session it has there ends (`validSince`), which also makes the provider refuse the old ID tokens
  for linking or changing the email. With an email to come back by, the number comes off too, here and there, and the
  owner is told; without one it's the account's only way in, so it stays for support to decide.
- Until the owner clears an email check by a link to the account's own email, nothing signs in, a linked Google account
  included; while support checks an account, a way in it didn't have before is refused (403 `account-check-required`).
  While any check stands the account follows nothing the provider says about its ways in, email or number.
- Clearing an email check takes off at the provider anything linked in the moment before the lockdown; support refusing
  a number takes the number off here and there and ends every session at the provider.
- None of it depends on phone sign-in being offered: with it off (the pilot, ADR 0070) no check starts, and an account
  checked before keeps working the same way.

**No account enumeration.** Asking for a code answers the same for a number with an account and one without; the words
on screen are the same for every number.

**Passkeys** are a quick fresh sign-in, never a way to sign in: proving one (`POST /v1/me/passkeys/proofs`) makes this
sign-in count as fresh for ten minutes.

**A browser's sign-in only.** Asking a permit, moving a way in off another account and every passkey call
(`/v1/me/passkeys`, its registrations, assertions and proofs) are `@BrowserSignInOnly` (ADR 0025): an API key can't
loosen how its owner signs in.

**Not now:** passwords, passkey sign-in, WhatsApp codes, our own SMS gateway, phone sign-in on the admin site.

## Alternatives considered

- **Our own SMS gateway (MSG91, Twilio).** Cheaper per text in India, but then we'd own the code, its checks, DLT
  registration and the abuse defense that Identity Platform gives with the token. Not now.
- **WhatsApp codes.** Cheaper and liked, but a second provider and a second channel to defend. Not now.
- **Matching accounts by email and merging them.** An address typed by someone else would join two people's money.
  Proof of each way in, and no merging, is the rule.
- **Our own limits only.** They don't stop a script that calls the provider directly with the public API key; the
  region policy and reCAPTCHA SMS defense do, and they're the provider's. Ours keep the bill and the people in check.
- **Refusing a recycled number outright.** It would lock out the real owner who simply hadn't signed in for a while.
  Support refuses one only after asking the person.

## Consequences

- Product owner's console steps (each project, staging and production): Identity Platform's Phone provider on; Settings,
  SMS region policy, allow India only; reCAPTCHA (Security, reCAPTCHA SMS defense) on ENFORCE after a short AUDIT; test
  numbers for development; a billing budget with an alert.
- The real profile on a local stack asks for at most 10 codes a day (ADR 0067), the texts the provider doesn't bill each day.
- A text costs money: the day's cap is the most a day can cost through the app, and the alert says when it's hit.
- Every `tokens_valid_after` change ends sessions, so a suspended person signs in again to read the decision and appeal.
- Open question: a change made straight at the provider (`verifyBeforeUpdateEmail` called with a stolen session) can't be
  refused by us; we sign out every device, log it and tell the person, and the provider emails the old address. A
  blocking function at the provider would refuse it outright.
- A number a check takes off (an email check as it starts, or support refusing it) is free for its new holder to sign up
  with; the owner adds it again from Account once they're back in.
