# 0106. Support topics, attachments and bug reports

- **Status:** Accepted
- **Date:** 2026-12-31

## Context

Support had seven topics, words only, and no way to report a bug. The console's "Reports" are reports about a session (ADR 0028), not bugs. A screenshot or a log often says more than words, and a fix needs to know the page and the version. Files from strangers are the riskiest thing support can take.

## Decision

- **Topics** are the server's one list (`GET /v1/public/contact`): the seven, and `bug`, `idea` (features and feedback), `business` and `security`. A form shows only what its topic needs.
- **A security report** is seen only with `tickets.security` (Owner, Trust & Safety): in lists, records, search, timelines, the Inbox and exports. It is due in a day and has a queue of its own. To anyone else it is not found.
- **A bug report is a ticket** with `support.bugs` beside it, one number for both. The person answers what happened, what they expected, the steps and whether it stops them. We add the page's path (never its query, ids replaced), the site, version, browser, system, window size, language, and the last error's type and trace id; it is shown before sending and one switch leaves it all out. Never cookies, tokens, form contents or console logs. An unexpected failure (`internal-error`) carries its trace id in the problem body as `reference`, so it can be found; a refusal never does, since another person's thing and no thing at all must read the same.
- **Severity** (critical, major, minor, trivial) starts from the person's answer; the ticket's priority stays the queue's. **States** are new, confirmed, in progress, fixed (with its release), or closed as a duplicate, can't reproduce, not a bug or won't fix, each closing with a reason. The person sees Received, We're on it, Fixed or Closed.
- **Duplicates** are linked to one main report by an admin. The console lists likely ones (same error type, page and version first, then similar titles by `pg_trgm`); nothing is linked by itself. The person's words and files never go to GitHub: the repository is public, so an admin types the link to their own commit or issue.
- **Attachments are for signed-in people only:** up to 3 PNG or JPEG of 5 MB and 16 million pixels, and 1 text log of 1 MB, through the upload path every file takes. The server judges content, not the name; decodes each picture and writes it anew, so nothing but pixels is kept; and serves a file only as a download, by a link that lasts a few minutes. A file is deleted with its row, by way of `support.dead_objects`, so a crash leaves nothing behind.

## Alternatives considered

- **A public bug tracker or GitHub issues:** the person's words and screenshots would be public.
- **A help-desk product:** another processor of people's data, and two places to work.
- **Attachments from people not signed in:** an open door for files from anyone, to spare a step. A reply by email may carry them under the same rules.
- **Keeping the picture as sent:** its metadata can hold where it was taken, and a file can be two things at once.
- **A table of bugs apart from tickets:** two numbers for one problem, and two conversations.

## Consequences

The console gains **Bugs** (`bugs.read`, `bugs.manage`) and notes on tickets. Decoding pictures costs memory, so one is decoded at a time. Telling people about their bug by email is the notifications round's work. We watch how often the likely-duplicate list finds the right one.
