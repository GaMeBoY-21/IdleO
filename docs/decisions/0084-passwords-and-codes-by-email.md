# 0084. Passwords, and codes by email in place of links

- **Status:** Accepted
- **Date:** 2026-12-26
- **Changes:** [ADR 0009](0009-identity-managed-provider.md): its "no passwords at all" is over, and email sign-in is a code we send, not a link Firebase sends. [ADR 0068](0068-phone-sign-in-and-linking-ways-in.md): what clears a number check is our own record of a code, and an email is added by a code

Sources:
- ADR 0018, ADR 0024, ADR 0036, ADR 0051
- Firebase's limits (5 sign-in link emails a day on the free plan, 20,000 links made without sending): https://firebase.google.com/docs/auth/limits
- Making a link without sending it (`returnOobLink`): https://docs.cloud.google.com/identity-platform/docs/reference/rest/v1/accounts/sendOobCode
- Password policy: https://docs.cloud.google.com/identity-platform/docs/password-policy
- NIST SP 800-63B, on length over symbols and refusing common passwords: https://pages.nist.gov/800-63-4/sp800-63b.html

## Context

Signing in by email meant opening the mailbox and a link every time, and Firebase's free plan sends five of those a day for
everyone together. The product owner asked for three ways in: a password chosen at sign-up, a code sent by email, and
Google. The one thing that must hold: nobody gets into an account without having proved its email is theirs, and a password
never proves that.

## Decision

**A code by email.** `POST /v1/public/email-codes` has Identity Platform make a sign-in link without sending it, keeps the
link's own code sealed, and emails a 6-digit code of ours. `POST /v1/public/email-codes/{id}/confirm` with the right code gives
the browser the link's code, once, and the browser finishes with `signInWithEmailLink`. So the provider still does the
sign-in and still marks the email proved. A code lasts 10 minutes, takes 5 tries, works once, and a newer one ends it. We
keep a keyed hash of it; the hash and the sealed link go as soon as it's used or over (`EmailCodes`). Asking answers the same
whether or not the email has an account.

**Limits** are counted in PostgreSQL as the SMS codes are, by hashes: one every 30 seconds and 5 an hour an email, 10 an hour
a device and an address, and 60 a day in all (`limits.email-codes-*`), since Resend's free plan sends 100 a day, notices
included. At four fifths of the day's codes `EmailCodesRunningLow` warns; at the ceiling the page says to use a password or
Google, and `EmailCodesCapReached` pages.

**A password** is the provider's: the browser gives it to Firebase and to nobody else, and our API is only told that one was set
(`PUT /v1/me/password`), so it can end the other sign-ins, write the security log and tell the person. Removing one
(`DELETE /v1/me/password`) is done by us at the provider. Both need a sign-in from the last 10 minutes. At least 10
characters, no rule about symbols; the browser refuses the person's own email or username and the most common passwords,
and Firebase's own policy enforces the length for anyone who calls it directly. The admin site never offers one, and the console
refuses a session that may have started from one.

**Signing up** is email, code, then "Choose a password", which can be skipped. The account is proved before a password exists.
**Forgetting it** is the same code, then a new password: no separate reset.

**What counts as proof.** Firebase gives an email link, our code and a password one name, `password`, so that name proves only
that the person knew something. A number check (ADR 0068) is cleared by our own record that the account's email had a code
confirmed around the moment the sign-in started (`EmailCodes.proved`), never by the provider's name.

**Password accounts a stranger makes.** Anyone can call Firebase directly and make a password account for an address that isn't
theirs. It stays unproved: the API refuses its tokens (403 `email-not-verified`) and the sign-in screen says what it says to a
wrong password. When the real owner types their code, the address and the password are first taken off the stranger's account, so the
owner starts with a clean one, without anything the stranger linked (`ProviderAccounts.releaseUnproved`).

## Alternatives considered

- **A paid Firebase plan, keeping links.** More emails, but still a second tab and a mailbox link each time.
- **Our own tokens after our own code.** Then we'd be an identity provider: signing keys, sessions, revocation. The link made
  without sending keeps all of that at Firebase.
- **Passwords in our own database.** We'd hold the hashes, the attempts and the leaks. No.
- **A reset email.** A second way to do what the code already does.

## Consequences

- **Leaving Firebase costs more.** ADR 0009 could leave with nothing to migrate. Firebase does export its password hashes
  (a modified scrypt, with the project's own key), so the next provider must read that format, or everyone with a password
  chooses a new one after signing in once with a code. Nobody would be locked out: every account with a password has a proved
  email, and a code to it signs in.
- **A code lets anyone holding the mailbox back in without the old password**, and choose a new one. That was already true of
  the link. The mailbox is the account's root; a password is a convenience, not a second factor.
- **A password set straight at Firebase**, by someone holding a stolen session that's minutes old, isn't told to us, so no
  notice goes out for it. The new-device notice does, and signing out everywhere ends it.
- **Email sign-in now depends on Resend as well as Firebase.** `EmailFailing` covers it, and Google and passwords don't need it.
- Changing the account's email in Account still uses Firebase's own link to the new address, which it sends itself.
