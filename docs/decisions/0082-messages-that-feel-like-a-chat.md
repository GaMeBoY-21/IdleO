# 0082. Messages that feel like a chat: ticks, typing, online, replies, edits and deletes

- **Status:** Accepted
- **Date:** 2026-12-22

## Context

Messages between renters and hosts (ADR 0078) worked, and felt like a form: the sender saw only a time, a mistake couldn't be taken back, an answer couldn't say what it answered, and a new message dragged a reader to the foot of the page. People expect what every chat gives them. Each of those things is also a new way to be wrong or to be abused:

- A tick that says "seen" when it wasn't is worse than none.
- "Online" and a last-seen time tell a stranger when someone's home is empty.
- Editing is a way round the contact check, and deleting is a way to send abuse and take it back before it's reported.
- Anything new that reaches the other side is something a block has to stop.

Bodies are sealed (ADR 0079), so SQL can't search them.

## Decision

**A tick never lies.** On their own message a person sees: sending, **sent** (the server has it), **delivered** (an app of the other side was given it), **seen** (it was on their screen). The words are on hover and for a screen reader, so the state never depends on colour.

- Positions live in `messaging.delivered_positions` and `messaging.seen_marks`, only move forward, and name the newest message **of the other side** that the app was actually given, never the thread's newest line.
- **Delivered:** each app acknowledges from any screen, once its stream has told it what arrived (`POST /v1/messages/delivered`, one call for every conversation together). An email is not a delivery.
- **Seen:** the read call, which the web app makes only while the tab is visible, the window has the focus and the message has been scrolled into view. A send no longer moves the sender's own read position.
- A message read before there were ticks, or with them off, says "Seen" with no time.

**Typing and online.** Typing is said at most every 3 seconds, lasts 6 without another word, and ends on send or an empty box. "Online" means an app of theirs has a stream open and was used in the last 2 minutes; otherwise "Active today" (the reader's day) or nothing, never a time. Both live only in Valkey with an expiry (`MessagePresence`), never in PostgreSQL or a log; with Valkey down they aren't shown. Writes wake the other side's streams on every instance through `ValkeyHints` (ADR 0053's pattern), and the 3-second re-read still covers a lost hint. The stream's `messages` event gains `arrived`; typing is a new `typing` event.

**Two settings, in Account, both on by default:** "Seen ticks" and "Show when I'm online". Each is mutual: off, a person neither shows it nor sees it.

**Replies, reactions, edits, deletes.**

- A reply keeps only the quoted message's id, so a hidden, deleted or erased original reads "Message deleted" in every quote.
- Reactions are a fixed set of six (👍 ❤️ 😂 😮 🙏 ✅), one a person a message, checked by the server, with no email and no unread count.
- One's own message can be **edited** for 15 minutes; the new words pass the length and contact checks as a send does, and every earlier version is kept, sealed.
- **Delete for me** removes a message from one's own side at any time. **Delete for both** takes one's own back within an hour; its line stays, and its words are kept sealed for 30 days, longer while a report about the thread is open, for a report's view only, then removed by the retention job (`rule: message-deleted-words`).
- A message Trust & Safety hid can't be edited or deleted. A version's seal is bound to its own row (`messaging.message_versions/...`), so it can't be passed off as the message.

**A number split over messages is refused.** The new words are checked joined to that sender's own messages in the thread from the 10 minutes around them, for the phone rule only, on send and on edit. The refusal names the part to change.

**Keeping conversations.** Pin (at most 3), mute (8 hours, a week, or until unmuted: no email, sound or count in the nav; still unread in the list), archive (back by itself on a new message, unless muted) and mark as unread. Each is one person's own, never shown to the other.

**Search and filter.** Search is inside one conversation: the server opens the caller's own thread in bounded runs (600 messages a call, 20 matches), newest first, and matches in memory. There is no plain-text index, and the words travel in a POST body, never a URL or a log. The list filters by username in the browser.

**Telling someone.** The tab's title carries the unread count. A browser notification (only "@name sent you a message") and a sound are each off until turned on, per browser; the permission is asked for only then.

**Safety.** A block ends every signal both ways from that moment: typing, online, delivered, seen, reactions; what was already seen stays. The same for a suspended or deleted account. A restricted person can't send, edit or react, and can still read and delete. A paused `messages` flag stops sending, editing, reacting and typing on the server; reading, deleting, blocking and reporting go on. A report's view shows edits, deletions, quotes and reactions, each marked, behind the same reason and access log.

**Limits.** 20 messages a minute in a thread, 40 in all, 500 a day; under 7 days old 8, 16 and 100. Acknowledgements, typing, reactions, edits, searches and reads each have their own limit per minute (`messaging.limits`, `identity` request limits).

## Alternatives considered

- **Exact "last seen".** It tells a stranger when a home is empty.
- **Delivered on the server's push.** A stream write can succeed into a sleeping laptop. Only the app's own word counts.
- **Seen on opening the conversation.** The message may be far above or below what's on screen.
- **Settings that hide only one's own signals.** One side would watch without being watched.
- **Editing without kept versions, or deleting without a wait.** Abuse could be sent, seen and unsent before it can be reported.
- **A search index.** A plain-text index would undo ADR 0079.

## Not built, and why

- **Photos, files, voice notes:** a picture of a UPI QR code or a phone number walks past the contact check, and pictures need abuse scanning we don't have.
- **Calls, link previews, forwarding, groups:** no need between one renter and one host.
- **End-to-end encryption:** ADR 0079's reasons stand.
- **Web Push with the site closed:** it needs a new production key, so it is a round of its own after launch.

## Consequences

- A conversation reads as a chat does, and what it says about the other person is true and theirs to turn off.
- More is personal data: positions, marks, reactions, versions and each person's settings, all in the export, erasure and retention (docs/reference/personal-data-map.md).
- Every new signal has to be checked against blocks, settings, restrictions and the flag; `MessagingConversationTests` holds those rules.
- A person can't take back words for good for 30 days, and the privacy notice says so.
