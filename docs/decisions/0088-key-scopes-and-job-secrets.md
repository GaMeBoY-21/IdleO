# 0088. API keys that do one thing, and secrets for a job

- **Status:** Accepted (adds to ADR 0025; settles what ADR 0019 left open about secrets)
- **Date:** 2026-12-28

## Context

An API key was `read` or `full` (ADR 0025). A script that only uploads files held a key that could also spend all the credit,
never ended, and said nothing of where it was last used. An outside review asked for finer keys, for one written list of what no
key can do, and for proof, over every operation, that nobody reaches another person's things.

ADR 0019 gave jobs no way to receive a secret: parameters are stored, shown on the session's page and passed as plain variables.
People need a token all the same, for a private or gated model, and a warning beside the field doesn't stop them pasting it there.

## Decision

### Scopes

- **Ten scopes:** `gpu:read`, `gpu:write`, `session:read`, `session:write`, `files:read`, `files:write`, `billing:read`,
  `images:read`, `images:write` and `messages`. Notifications go with sessions, and support tickets and appeals with `messages`.
  `gpu:write` is there because keys could already pause, resume, rename and test their owner's laptops: without a scope of its
  own that would have gone, or hidden inside another.
- **Every `/v1` handler says once what a key needs:** `@NeedsKeyScope`, `@OpenToAnyKey` (who the key belongs to, the list of keys, revoking
  one, whether a username is free) or `@BrowserSignInOnly`. The control plane refuses to start if one says nothing or two things
  (`KeyScopeCheck`), and the contract carries it as `x-key-scope`.
- **`read` and `full` stay as named sets.** `read` reads what a key could always read, and `full` is a list written out in
  `KeyScope.FULL`, so a scope added later is never given to a key made before it.
- **The page offers** Look only (`read`), Run jobs (`gpu:read`, `session:*`, `files:*`, `images:read`), Everything (`full`) and
  Custom. `idleo login` asks for the eight scopes its commands use, not messages or a host's laptops.

### What no key can do

`@BrowserSignInOnly` is the one list, `KeyRules` the one place that enforces it, and `KeyRouteTests` names every call on it: keys
themselves, saving, replacing or deleting a secret, the Terms, the account and how it signs in, its data and its deletion, adding
credit, refunds and billing details, payout details and PAN, and linking, pricing and removing a laptop.

Revoking isn't on it. A `full` key goes on revoking its owner's other keys, which is how a leak is stopped from a terminal. A key
with scopes of its own revokes only itself, so one that leaks can't lock its owner out of the others.

### An end, a limit, and being noticed

- **An end date** is optional; 90 days is suggested. After it the key is as if revoked.
- **A monthly limit** is checked in the booking's own transaction, under the lock that already protects the renter's credit. Each
  session counts at the most it could still cost until it settles, then at what it did cost, so jobs booked together can't pass
  the limit. The month is the calendar month in UTC.
- **Last used** says when and from which country, as Cloudflare names it, and no address is kept.
- **The owner is told** of every new key, whatever their other choices, and once of a key nobody has used for 90 days.
- **One press revokes.** A key is quick to replace and a leak is not. The event streams a revoked key holds open end within
  20 seconds.
- **A key in a public repository** is recognised by `idleo_` and 52 characters. Joining GitHub's programme is
  docs/runbooks/github-secret-scanning.md; nothing is built until they answer.

### Nobody reaches another person's things

The tests are written from `api/openapi.yaml`, not from a list somebody keeps. `AccessMatrixTests` asks for every path with an id
as another person, by sign-in and by key, and compares the answer's status, headers and body with the one for an id that never
existed. `AnotherPersonsThingsTests` does the same for lists, filters, cursors, ids inside a body, replayed Idempotency-Keys and
fields that aren't the caller's to set. A new operation or field neither knows fails the build.

### Secrets

- **Saved by name** in Account, after a fresh sign-in, and never shown again. Each is sealed with a key of its own
  (`SESSIONS_SECRETS_SEALKEY`), its associated data naming its row.
- **A booking names the secrets its job gets.** The value is opened when the session starts and travels only in that delivery's
  `StartSession`: never in the outbox, the offer or a log. It lives in the runner's memory and in a read-only,
  memory-backed file that only its own container has, `/run/secrets/<name>`; on a ramfs, since a tmpfs can be swapped to the disk. It's a variable only if asked,
  because a variable is inherited by every program the job starts.
- **`secret_count` goes beside them,** so an agent that got fewer than the session has refuses the start instead of running the
  job without them. A laptop whose app is too old isn't offered such a session.
- **Known values are masked in the job's log** before it leaves the laptop, across line and chunk boundaries.
  Until then what a job prints waits as it is on the session's encrypted disk (ADR 0038), whose key is only in memory, out of the
  job's sight and gone with the session. Keeping it in memory instead would let a job that prints a lot fill the laptop's.
- **We say the truth beside the field.** The laptop is its owner's, and they could read a secret while the job runs. Nothing above
  changes that, so the page asks for a token that can only read, only what the job needs, revoked afterwards.
- **A token typed into a parameter is stopped before booking** (`PastedTokens`: Hugging Face, GitHub, AWS, `sk-` and our own keys),
  with where it goes instead. Only shapes nothing else has, so an ordinary command never trips it.

## Alternatives considered

- **Scopes per session or per file.** Nobody has asked for it, and a person couldn't tell from the list what a key may do.
- **Giving old `full` keys only today's Everything by reference.** Then the next scope would reach keys made before it.
- **A monthly limit checked against what sessions have cost so far.** Ten jobs started together would each see an empty month.
- **A confirmation before revoking.** It guards against a slip that costs a minute, and delays the one time speed matters.
- **Giving secrets only as variables.** It's what most tools do, and it leaks them into crash reports and child processes.
- **Keeping values from the owner** (encrypting to the container, a secure enclave). A gaming laptop has none that covers the GPU,
  and its owner is its administrator. Claiming it would be untrue.
- **Refusing secrets altogether.** People would go on pasting tokens into commands, where they're kept and shown.

## Consequences

- A release before this one reads a key with scopes of its own as unknown and refuses it, so during a canary such a key can fail
  until the rollout ends.
- Secrets work in production once `SESSIONS_SECRETS_SEALKEY` is set (docs/runbooks/secrets.md) and on laptops with the app that
  carries this runner. Until then the page says they aren't available, or no laptop fits.
- A link given as an input isn't checked for tokens: presigned links look like them.
- Masking knows the value as saved. A job that prints it encoded or in pieces gets it into its log.
- To watch: how often a session that names a secret finds no laptop.
- Open question: whether owners reading a secret should be named in the host terms as they name looking inside a job. LEGAL(confirm).
