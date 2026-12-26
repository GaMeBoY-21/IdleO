# Inviting people

Invites are made in the admin console, under Invites. Nobody needs a command for this, except for the very first account (below).

## Invite a friend

1. Open **Invites** and press **Invite a friend**.
2. Say who it's for (only you see it), what it opens (renting and hosting, unless you change it), and how much free credit it brings (₹100 unless you change it; 0 is fine; hosting alone has none).
3. Press **Make the invite**, then **Copy message**, **WhatsApp**, or **Share** where your browser has it. The message is shown this once.

The link works once, for 30 days. Your friend opens it, signs in, agrees to the terms and chooses a username; the code is used by itself and the credit is there. They never type it. They need to sign in with the browser they opened the link in; if they switched, they open the link again there.

**The list** shows each invite as waiting, used and by whom, expired or cancelled, with its credit:

- **Cancel** an invite nobody has used, when you lost its message or sent it to the wrong person. Its credit no longer counts against your limit.
- **Credit owed** means the friend is in but the credit couldn't be given, for example past the ₹20,000 a wallet can hold. You're told in the bell. Press **Give it now** on its row once what it names is put right; it's never given twice.

**The limits** (ADR 0083): at most ₹1,000 an invite, and ₹5,000 by one admin in any 24 hours, together with credit given on Users. An invite nobody has used keeps its share until it's used, cancelled or expired, so at ₹100 each you can have fifty waiting. An invite with credit needs the Owner role, or one that can both make invites and adjust money.

**Make invite codes** makes up to 200 at once, without credit, for a class or an event. The rest of this page is about codes.

While access is by invitation (ADR 0024), a new account is **waiting** after its first sign-in. A waiting account can read and rename itself and enter an invite code; every other call answers 403 `invite-required`. A code activates the account, once. Accounts that signed in before invites existed are active.

Access stays by invitation until the paid pilot. `identity.invite-only` (the environment variable `IDENTITY_INVITE_ONLY`) is `true` unless something sets it to `false`: the test profile does, and so does `scripts/e2e/agent-online.sh` (`E2E_INVITE_ONLY=true` turns it on for a run).

## Codes from the command line

Only for the first account on a new deployment, before there's an admin to open the console. It's the control plane's operator command:

```
OPERATOR=<handle> java -jar control-plane.jar --spring.profiles.active=prod,ops create-invites --count 5 --note "hackathon" [--expires 30d] [--unlocks renting|hosting|both]
```

- `--count`: 1 to 200 codes.
- `--note`: who they are for, such as `hackathon` or `friend`. It's kept with each code and never shown to the person.
- `--expires`: optional; a number of days or hours, like `30d` or `12h`. Without it a code never expires.
- `--unlocks`: optional; which side of the account the code opens (ADR 0058): `renting` (the renter app), `hosting` (the host site) or `both`, the default. Someone with one side can enter a second code for the other: on the site they can't use yet, a page says so and takes it. A code that would unlock nothing new for them isn't used up. The console's Invites screen makes codes of each kind too, and its list says what each unlocks.

Locally, against the `scripts/e2e/agent-online.sh --keep-running` stack:

```
COMPOSE_PROJECT_NAME=idleo-e2e OPERATOR=<handle> ./mvnw -q spring-boot:run -Dspring-boot.run.profiles=local,ops -Dspring-boot.run.arguments="create-invites --count 1 --note local"
```

It prints each code once, like `IDLE-7K2Q-9XMD`:

```
made 2 invite codes for "friend", each valid for 30 days
They are shown only now; only their hashes are kept. Each works once.
  IDLE-7K2Q-9XMD
  IDLE-4PRW-HT6E
```

**Copy them now.** Only a keyed hash of each is stored (HMAC-SHA-256 under `IDENTITY_INVITE_CODE_KEY`, docs/runbooks/deployment.md), so a lost code can't be looked up, and a copy of the database alone can't be used to work codes out: make another.

When the key changes, and once when codes moved from plain hashes to keyed ones (V35, Oct 14), every unused code stops working. Make new codes for anyone who was given one and hasn't used it yet.

## Hand one out

For a code from **Make invite codes** or the command: send it in a private message. The person types it on the page after their first sign-in; capitals, lower case, dashes and spaces don't matter.

## What the person sees

- **A wrong, used or expired code** is answered the same way each time (`invite-invalid`), so a guess learns nothing about which codes exist.
- **Five tries an hour** for each person, right or wrong. The sixth is `too-many-attempts`, even with a good code, until an hour after their earliest try in the last hour. A person who is locked out waits; nothing is needed from you.
- **A used code** records who used it and when (`identity.invite_codes.used_by`, `used_at`).

## Checks and trouble

| Question | Answer |
| --- | --- |
| Was a code used? | Invites in the console: its row says by whom. |
| Someone says their code doesn't work | It's wrong, used or expired, and the app can't say which. Its row in Invites says which; if it's used by someone else, invite them again. |
| Someone typed a code and is still waiting | They hit the limit, or the code wasn't theirs. Ask them to try again in an hour, or give them a new code. |
| A code was sent to the wrong person | If nobody has used it, press **Cancel** on its row. |
