# 0078. Messages between renters and hosts

- **Status:** Accepted
- **Date:** 2026-12-14
- **Added to by:** ADR 0082 (ticks, typing, online, replies, reactions, edit, delete, search; new limits, and "plain text" now shows code in monospace)

## Context

A renter whose job failed on someone's laptop, or a host who wants to say "I'll be offline tomorrow", has no way to say so except through support. People who have rented from each other want a short, plain way to talk, and the platform has to keep that talk on IdleO:

- **Safety and money.** A conversation is where people are steered off the platform: "pay me on UPI and I'll give you a discount", a phone number, a link to another app. Payments outside IdleO lose the two witnesses (ADR 0017), the dispute process (ADR 0028) and the host's tax records.
- **Privacy.** Neither side should learn the other's name, email or number (ADR 0037, ADR 0068). Usernames (ADR 0077) give each side a name to show.
- **No cold messages.** Nobody should be able to message a stranger: there is no directory of hosts or renters and there won't be one for chat.
- **Moderation without surveillance.** Trust & Safety must be able to act on a report, but admins must not read private conversations at will.

## Decision

**A Modulith module of its own, `messaging`**, with its own schema. It reads sessions and hosts only through their public APIs and events, and identity's `Usernames` and `ContactHandles`.

**One thread for each renter and host**, the host being the account that owns the laptops (`messaging.threads`, unique on the pair). It is opened only by a session between them that really ran: `SessionStarted` once the session has started on a host, or `SessionEnded` with a start time. No endpoint creates a thread, and renting your own laptop opens none. Every later session between them joins the same thread as a chip: the session's id and its GPU model only, never the laptop's own name (`messaging.thread_sessions`).

**What can be said:**

- Plain text, 1 to 2000 characters as people count them (code points), trimmed. Links are shown as text and never made clickable; no attachments, images or formatting.
- A message that looks like contact details or a way to pay (a phone number, an email address, a UPI ID, card or bank details, another messaging app) is refused with `message-holds-contact-details` and its `kind`, by the one detector usernames use (`identity.ContactHandles`). Nothing is sent, so nothing needs hiding later.
- A message may name one of the sessions between them (`sessionId`), shown as "about session #8f2a".
- When someone changes their username, each of their threads gets one line "now @newname" from their side.

**Blocking:** either side can block the other in a thread (`PUT /v1/messages/threads/{id}/block`). While either block stands neither can send (`messages-blocked`), and both can still read what's there. Unblocking takes away only your own block.

**Limits**, counted in PostgreSQL from the sender's own messages, one send at a time per sender (an advisory lock), refused with 429 `too-many-messages` and `Retry-After`: 6 a minute in one thread, 12 a minute in all and 300 a day; an account less than 7 days old 3, 6 and 60 (`messaging.limits`). Sending and reporting take an Idempotency-Key, so a retry never sends twice.

**Unread and live:** each side has a read position (`messaging.read_positions`); what the other side wrote after it is unread, hidden messages and rename lines aside. `GET /v1/messages/unread` gives the nav its count (up to 99). `GET /v1/messages/events` is a Server-Sent Events stream (`MessageStreams`, the same shape as the session streams): the unread count on connect and whenever the person's threads change (activity, a block, a hidden message, a rename), read every 3 seconds and at once on the instance that took the write; at most 4 open per person, closed after 10 minutes. The web app follows it through `stream.ts`.

**Email, at most once an hour per thread:** a job every 5 minutes (`MessageDigests`, one instance at a time) finds messages unread for 10 minutes and publishes `MessagesWaiting` (durable, through the outbox) for a side not emailed about that thread in the last hour. The notifications module sends it as the kind `messages` ("Unread messages"), through Resend like every other email; the person can turn it off for email or for the app under Account, notifications. The email says who (`@username`) and how many, never the words: an email leaves IdleO.

**Reports, and the only way an admin reads a thread:** either side can report the thread, or one of the other side's messages in it, with a reason (`spam`, `abuse`, `pay_outside`: asking to pay or talk outside IdleO, `unsafe_or_illegal`, `other`) and optional details; one open report per side per thread (`report-already-open`). Each report is a `WorkQueue` item, `message-report`, due in 24 hours (`queues.sla_targets`), on the console's lists engine (`message-reports`, ADR 0052). The report's page shows who reported whom, why and what came of it, but not the thread: the admin asks for the thread with a reason (`POST /admin/v1/message-reports/{id}/thread`), and the reading goes in both people's access log (`identity.personal_data_access`, field `message_thread`) with the admin and their reason before anything is shown. Every reading is logged, the same admin's again too.

**What Trust & Safety can do**, each one report at a time and never in bulk (ADR 0053), each with a reason, an Idempotency-Key and the record's `If-Match` (ADR 0051), each in the audit log:

- hide a message: both sides stop seeing it; it's kept for the report and an appeal (`messages.hide`);
- warn the reported person through the ladder's templates `renter-messages-warn` and `host-messages-warn` (`AccountWarnings`), which decides the report as `warned`;
- restrict them from sending, in every thread, for 1 to 90 days (`messaging.restrictions`): sending is refused with 403 `messages-restricted` and `until`, reading goes on; decides the report as `restricted`; it can be lifted early;
- resolve with `no_action`, `hidden`, or `suspended` after using the ladder on the person's page: a suspension is the ladder's (ADR 0053), never messaging's.

Two permissions, `messages.read` and `messages.moderate`, held by the Owner and Trust & Safety.

**A kill switch:** the kernel flag `messages` (Trust & Safety), which starts paused. While it's paused nothing can be sent (503 `paused`), and reading, blocking and reporting go on; the screens say "Messages are paused". Maintenance mode refuses sending like every other `/v1` write.

**Personal data (ADR 0037):** the export holds the person's threads, the sessions in them and what they sent, never what the other side wrote, plus their reports. Erasure empties every message they wrote, keeping the line as `erased` so the other side's history still reads in order ("Message removed with its account"), takes their name off their reports and deletes any restriction; the other side keeps their own words and sees "Deleted account". A thread is deleted, with everything in it, 2 years after its last message (`rule: message-threads`, LEGAL(confirm)). The privacy notice and both sets of terms say so.

**The web app:** a Messages screen on the renter app and the same screen on the host site, each a lazy chunk, with loading, empty, error, stale and paused states; a Messages item in the nav with the unread count; "Message the host" and "Message the renter" on a session's page. The console has a message reports list and a report page.

## Alternatives considered

- **Relaying messages by email.** No new screens, but replies would leave IdleO, contact details would travel freely and nothing could be moderated or erased.
- **A chat service (Stream, Sendbird, Twilio Conversations).** Fast to build, but every message would be personal data held by another company, outside the export, erasure and retention we owe, and paid per user.
- **WebSockets.** Two-way, but a second kind of connection for the cluster, the ingress and the tests. The session streams already use Server-Sent Events, and sending is an ordinary POST.
- **Hiding contact details after sending (masking).** The message would look broken and the person would rephrase to get round it. Refusing before sending tells them plainly why.
- **Letting admins search and read any thread.** Simpler moderation, but a surveillance tool. A report, a reason and the access log are the price of reading.
- **Opening a thread at booking.** People would message a host before anything ran, which is a directory by another name; a session that ran is the proof they've done business.
- **A block on the person, everywhere.** A thread already is one pair, so blocking in the thread is the same thing, and it stays visible where it happened.

## Consequences

- Renters and hosts who have done business can talk, without either learning who the other is.
- Trust & Safety has a new queue with a 24-hour target, and a reason to give for every reading.
- The contact-details detector now guards money: a gap in it is a way off the platform. Its tests are `ContactHandlesTests`.
- The product owner turns the `messages` switch on in the console once the legal texts are reviewed (docs/runbooks/message-reports.md).
