# 0077. Usernames

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

Renters and hosts are about to talk to each other (ADR 0078). Until now nobody saw anybody else: a session showed a laptop's name, and an account's display name, email and phone number stayed with IdleO and the admins (ADR 0037, ADR 0068). A conversation needs a name for each side that:

- is never the person's real name, email or number, so talking doesn't hand over contact details or an identity;
- is one account's only, for good, so nobody can pass for someone who renamed or left;
- can't say "IdleO support", can't be obscene and can't smuggle a phone number;
- every account has before the first message, so no screen ever needs a fallback.

The account already has a gate for the steps before anything else: the Terms (ADR 0037) and the invite code (ADR 0024), with `@OpenToWaitingUsers` marking the calls that set an account up.

## Decision

**Every account has exactly one username**, `identity.users.username`, stored lowercase:

- 3 to 20 characters of `a-z` and `0-9`, with single `.` or `_` between them, starting with a letter. ASCII only, so a look-alike letter from another alphabet can't pass for someone (`UsernameRules.normalise` lowercases ASCII alone: the Kelvin sign doesn't become `k`).
- Unique case-insensitively: a unique index on `lower(username)`. Every name ever claimed is a row of `identity.usernames`, keyed by the name, so a race for one name has one winner (8 people at once in `UsernameTests`).
- A name is never anyone else's again: renamed, reset by an admin or taken away with a deleted account, its row stays with `released_at` and the reason. Erasure clears the row's `user_id`, so the retired name is tied to no one (ADR 0037).

**Refused names are one file**, `control-plane/src/main/resources/identity/reserved-usernames.txt`, read by `UsernameRules`, with a unit test per rule (`UsernameRulesTests`):

- our own and official words (`idleo`, `admin`, `support`, `official`…), anywhere in the name, at its ends, or as the whole name or one of its parts, by how easily the word hides inside an ordinary name;
- the sites' route words (`account`, `sign-in`, `book`…);
- obscene words in English and Hindi, read with the separators taken out and the usual digit-for-letter swaps (`0` for `o`, `1` for `i`…);
- anything that looks like contact details, by the same detector messages use (`identity.ContactHandles`), and any 8 digits.

**The first sign-in asks for it.** After the Terms and before the invite code, the app shows "Choose a username": the name is checked as it's typed (debounced 400 ms), a taken one offers free names like it (`asha` → `asha.k`, `asha_21`), and a muted line says "Others you rent with will see this. Don't use your real name." Until it's chosen the API refuses every call but the `@OpenToWaitingUsers` ones with `username-required` (`AccessRules`, `UsernameGate`: a yes is kept a minute, a no is always asked again), and the app sends the person to the step. Accounts made before this meet the same step at their next visit. The console's routes are exempt: an admin's work isn't waiting on their app account. So is a held account's `@OpenToHeldAccounts` calls (amended 2026-12-14, after the end-to-end run found an account suspended before it chose a name unable to appeal): reading its standing and appealing never wait on a name.

**It changes in Account → Profile**, at most once every 30 days from the last choice (the first included), after a sign-in in the last 10 minutes or a passkey tap, and only from a browser (`@BrowserSignInOnly`: a stolen key can't rename an account). The change goes to the security log (`username_chosen`, `username_changed`, `username_reset`) and publishes `UsernameChanged`, so the other side of each conversation is told "now @newname" once.

**Trust & Safety can make someone choose again** (`usernames.reset`, owner and trust_safety): `POST /admin/v1/users/{id}/usernames/reset` with a reason, `If-Match` and an Idempotency-Key. The name is retired, the person is told, the audit log keeps it, and the account meets the first-sign-in step again. The console finds a person by any name they have held (`@name` in the users search) and shows the history (`GET /admin/v1/users/{id}/usernames`, `users.read`).

**The API:**

- `GET /v1/usernames/{name}/availability`: `available`, `yours`, `taken`, `reserved` or `invalid` (with what to change), and up to three free suggestions. Nothing about whose a taken name is. Limited per person: 20 a minute and 120 an hour (`limits.username-checks-per-*`).
- `PUT /v1/me/username` with an Idempotency-Key: refusals `username-taken` and `username-reserved` (with `suggestions`), `username-invalid`, `username-change-too-soon` (with `changeableFrom`), `fresh-sign-in-required`.
- `GET /v1/me` carries `username` and `usernameChangeableFrom`. The SDK has `Client.username_available`; choosing is the browser's.

**A deleted account shows as "Deleted account"** wherever a name is shown (`Usernames.shown`), never its old name. There is no public profile and no search by username outside the console.

**Expand and contract (ADR 0046):** the column is nullable in this release. A later release, once every active account has a name, makes it `NOT NULL` for every account that isn't erased (docs/runbooks/usernames.md says how to tell, and the migration's shape).

## Alternatives considered

- **Display names, as they are.** They are real names by design (the Profile asks for a name) and not unique. Showing them would hand every renter the host's name.
- **A generated handle (`host-4821`).** Nothing to choose and nothing to moderate, but nobody recognises a number, and people pick a real name elsewhere to make up for it.
- **Unicode names.** More people could write their own script, but look-alike letters make impersonation cheap, and every filter would need confusables tables. ASCII now; another script can be added with its own rules.
- **Freeing a name some time after its owner leaves.** Cheaper on names, but someone could take a departed host's name and be trusted by their old renters. Names are plentiful at 20 characters.
- **The availability check answering who holds a name.** It would be a directory of accounts. It answers only available or taken.
- **A Modulith module of its own.** The name is the account's, read on every gated call, and its gate is identity's. The contact-details detector sits in identity's public API so messaging can use it without a cycle.

## Consequences

- Every account has a name before it can do anything else, so messages, the console and later features can always show `@name`.
- An extra step at the first sign-in, and one for every existing account at its next visit.
- The reserved list needs care: too broad and ordinary names are refused (`rand` inside `brandon`), too narrow and abuse gets through. Each rule has a test, and a word that hides inside common names is matched only as a whole part.
- Every place that makes accounts makes a name too: the test helpers, the stack scripts (`stack_choose_username`), the load seed and production's smoke test.
- Open question: whether names should be offered in other scripts once the product opens beyond India.
