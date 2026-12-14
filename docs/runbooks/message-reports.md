# Message reports

Renters and hosts who have had a session together can message each other (ADR 0078). Either can report the conversation, or one message in it. Each report is a `message-report` in the console's inbox, due in 24 hours; past that, `QueueTargetBreached` goes in the daily digest (docs/runbooks/alerts.md#queue-target-breached). Trust & Safety and the Owner hold `messages.read` and `messages.moderate`.

## Working a report

1. Open it from the inbox, or the console's **Message reports** list (oldest open first). The page says who reported whom (both by `@username` and account id), the reason, their details, and whether either side is restricted. It doesn't show the conversation.
2. **Read the conversation** only if the report needs it, and give the reason in plain words ("checking the reported message about payment"). The reading goes in both people's access log with your name and reason before anything is shown, every time. Hidden messages show, marked; the reported one is marked too.
3. Decide, with a reason each time:
   - **Nothing broke the rules:** resolve as *No action needed*.
   - **One message broke them, the person otherwise didn't:** **Hide** it (both sides stop seeing it; it's kept for an appeal), then resolve as *Hidden*.
   - **They broke the rules:** **Warn** them. This uses the ladder's messages warning (`renter-messages-warn` or `host-messages-warn`), tells them, counts against their account for a while, and resolves the report.
   - **They keep doing it, or it's abuse, a scam, or unsafe or illegal:** **Restrict** their messages for 1 to 90 days. They can't send in any conversation and can still read. This resolves the report. A later restriction replaces the earlier one.
   - **It's serious enough for the account:** use the ladder on their page in Users (suspend, ADR 0053), then come back and resolve the report as *Suspended*. Messaging never suspends anyone itself.
4. Every action is one report at a time. There's no bulk action here, by design.

The reporter isn't told the outcome. If they write to support, say the report was looked at and acted on where needed; never say what happened to the other person.

## Lifting a restriction early

On the report's page (or any report of that person's), **Lift** the restriction with a reason (`POST /admin/v1/message-restrictions/{userId}/lift`). It's in the audit log.

## Someone says they can't send

The answer they saw says why:

- **"Contact details and payments stay on IdleO"** (`message-holds-contact-details`): the message held a phone number, an email address, a UPI ID, card or bank details, or another messaging app. That's the rule, not a fault. If an ordinary message is refused by mistake, fix the detector (`identity.ContactHandles`) with a test in `ContactHandlesTests`, and ship it; never turn the check off.
- **"blocked"** (`messages-blocked`): one of them blocked the other. Only the one who blocked can unblock. Admins don't unblock.
- **"restricted"** (`messages-restricted`): Trust & Safety restricted them, until the date shown.
- **"sending quickly"** (`too-many-messages`): 6 a minute in one conversation, 12 a minute in all, 300 a day; under a week old, 3, 6 and 60. It says when to try again.
- **"Messages are paused"** (`paused`): the `messages` switch is paused.
- **No conversation at all:** a conversation opens only after a session between them that really ran. A booking that never started opens none, and renting your own laptop opens none.

## The switch

`messages` (Flags in the console, Trust & Safety) stops all sending at once; reading, blocking and reporting go on, and running sessions are untouched. Pause it for a spam wave or a fault, with a reason. It started paused: the product owner turns it on once the privacy notice and the terms are reviewed (docs/site/legal/), by resuming it in **Flags** with a reason.

## Emails

Someone with messages unread for 10 minutes gets one email per conversation at most once an hour, naming who and how many, never the words. They can turn it off under Account, notifications (kind `messages`). An email that isn't arriving is docs/runbooks/email.md.
