# Working a bug report

A bug report is a ticket with what a fix needs beside it, under the same number. **Bugs** in the console shows the reports; the conversation with the person is its ticket. You need `bugs.read` to look and `bugs.manage` to decide (ADR 0106).

## Sorting a new one

1. Read what happened, what they expected, and the steps. The page, version, browser, window and last error are there if they left the details on.
2. A trace id is a server error's: search the traces for it.
3. Set the **severity**. It starts from their answer: "I can't go on" is critical, "I can get round it" major, "It's small" minor. The ticket's priority in the Inbox is the queue's own.
4. Look at the likely main reports before anything else. The same error type, page and version come first, then similar titles. You decide: nothing is linked by itself.
5. Set the area and who has it.

## Its states

- **New**, then **Confirmed**, **In progress**, **Fixed**. Fixed takes the release that holds the fix.
- **Duplicate** names its main report. **Can't reproduce**, **Not a bug** and **Won't fix** each take a reason.

The person sees four words only: Received, We're on it, Fixed, Closed. A duplicate shows its main report's.

## The link to GitHub

The repository is public. Put the link to your commit or issue in the report, and never copy the person's words, screenshot or log to GitHub.

## A security report

A report about security is a ticket with the topic **Security**, not a bug: only the Owner and Trust & Safety see it. See [breach.md](breach.md) if data may have been reached.
