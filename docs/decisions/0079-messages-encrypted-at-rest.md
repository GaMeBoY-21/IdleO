# 0079. Messages encrypted at rest (not end to end)

- **Status:** Accepted
- **Date:** 2026-12-14

## Context

Renters and hosts write to each other in threads (ADR 0078). The words are the most private thing the platform stores about them after PANs (ADR 0040), and until now `messaging.messages.body` held them as plain text. Anyone with a copy of the database could read every conversation: a leaked backup, a restore drill's copy, a database credential or a read-only query someone shouldn't have run.

The platform must still do things with the words that only a party holding them can do:

- **Refuse contact details and ways to pay before anything is stored** (`identity.ContactHandles`, ADR 0078). That check is the reason threads keep people on IdleO, and it can't run on ciphertext.
- **Act on a report.** Trust & Safety reads a reported thread, with a reason written to both people's access logs first (ADR 0051, ADR 0078). It must see what was written.
- **Give people their data and erase it** (ADR 0037): each person's export holds what they sent; erasure clears it.
- **Show the thread in every client a person signs in on**, phone and laptop, with no keys to carry between them.

PANs are already sealed the same way (ADR 0040) with the kernel's `Sealer`, and registry tokens too (ADR 0042).

## Decision

**Every message body is sealed at rest in the server, under a key of messaging's own.** It is encryption at rest, not end to end: the control plane can open every message, and does so only where the cases above need it.

- `MessageSeal` seals with the kernel `Sealer` (AES-256-GCM, a fresh 12-byte nonce each time) under `messaging.seal-key`, 32 bytes, from the environment only (`MESSAGING_SEALKEY`, a SOPS Secret). The associated data names the row: `messaging.messages/<thread id>/<message id>`. A sealed body copied into another message, or another thread, fails to open instead of showing someone else's words there.
- **Order on write:** the words are trimmed, counted and passed by `ContactHandles` first; only words that may be stored are sealed, into `body_sealed`. A refused message is never sealed or stored.
- **Opened only in the server:** the thread view, the list's last line, the admin's report view, the export and the email digest (which never holds the words) open through `MessageSeal.open`. Nothing outside the control plane ever sees the key or a sealed body.
- **Production refuses to start** without the key, or with the tests' committed one (`ProductionSettingsGuard`), like the PAN key. `scripts/go-online/secrets.sh` makes it once and keeps it in `made.env`; preflight checks every sealing key there is 32 bytes; the local stack's comes from `scripts/dev-ca.sh`.
- **Expand and contract (ADR 0046).** V125 adds `body_sealed`, lets `body` be null and replaces the rule that tied an erased line to an empty body with one that also allows sealed words (V126 validates it). New lines are written sealed; `MessageSealing` seals the lines written plain before, 200 at a time every `messaging.seal-plain-every` (5 minutes), each row only if it is still unsealed and unchanged. A later release drops `body` with a `-- contract:` line once the backfill has run on production.
- **Erasure** clears `body_sealed` and `body` together; the line stays, marked erased (ADR 0078).

## Alternatives considered

- **End-to-end encryption** (keys on each person's devices). It would stop the platform reading messages at all, and with them the contact check before storing, Trust & Safety acting on a report, the export and a thread that shows on a new phone. Each of those is a promise ADR 0078 makes for safety and money. It also needs a key directory and device management we don't have. It may come later for a kind of message that needs none of them; it is not this.
- **The database's own encryption** (disk or tablespace encryption, or pgcrypto with the key in SQL). Disk encryption doesn't protect a backup, a dump or anyone with a connection; pgcrypto puts the key in queries, where logs and `pg_stat_statements` can keep it. Sealing in the application keeps the key out of PostgreSQL entirely.
- **One key for everything sealed** (the PAN key). A leak or rotation of one would touch the other; a key per kind of data keeps each one's blast radius and re-sealing step its own.
- **Sealing without associated data.** Anyone able to write to the table could move a sealed body between rows, or threads, and have it shown as said there. Binding it to its thread and message stops that at no cost.

## Consequences

- A copy of the database, a backup or a stray query shows ciphertext. Reading a conversation now needs both the database and the key, which is only in the control plane's Secret.
- The key seals stored data: losing it loses every message, and changing it alone makes them unreadable. Keep it in the password manager with `made.env`; rotate it only when it has leaked, and only with a re-sealing step (docs/runbooks/secrets.md).
- Searching or filtering by words in SQL is no longer possible. Nothing does that, and nothing should.
- **Until the contract release**, the release before this one, still serving during a canary, reads a sealed line's `body` as empty. The `messages` flag is off before launch, so no one sees that; if threads are live at the next such step, ship the contract only after the backfill and a release that reads sealed lines.
- A send's saved answer for its Idempotency-Key (`messaging.idempotency_keys.response_body`) still holds the words, unsealed, for the day it is kept (`rule: idempotency-keys`). Open question: seal answers there too, if a day is too long.
- The control plane can read every message. That is the trade this decision makes, and it says so: the privacy policy must call this encryption at rest, never end to end.
