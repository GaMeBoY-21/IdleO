---
title: FAQ
description: Short answers about what we provide, what it costs, what happens when things go wrong, and who can see what.
order: 7
path: /docs/faq/
---

## What do you provide?

The GPU. You bring your own model, data and code. We don't supply models, and no service we offer does.

## What does it cost?

You pay for each minute your session runs, at the price of the GPU you picked. See [Pricing](/pricing/) for today's price ranges, from live figures. A minute that has started counts as a whole one.

## What is the hold?

When you rent a GPU we set aside up to 30 minutes of its price from your credit. It's a hold, not a charge: it is released as your session settles, and anything not used goes back to your available credit.

## What is the spending cap?

The most a session may cost you, shown before you rent. When it is reached, the session saves a checkpoint and stops. A session never takes your credit below zero.

## What if the host's laptop goes offline?

Unless you chose otherwise when you rented it, the session moves to a similar GPU at the same price or less and carries on from your last saved checkpoint. If you chose to stop instead, it ends there and you keep what was saved. Minutes after that checkpoint are not charged, and any already charged are given back.

## Who can see my files and results?

You, and the job that runs them. The host never sees who you are, your inputs or your settings. Your uploads are kept in My files until 30 days after a session last used them, and you can delete them yourself at any time.

## Is it safe to run my code on a stranger's laptop?

Hosting is by invite for now, and opens to everyone after our safety tests on real Windows laptops. Your job will run in a sandbox: a plain user, a read-only system, no host folders mounted, no special privileges, and no way out to the host's home network. The host's own files will be out of reach.

## How big can my uploads be?

A folder of up to 1,000 files, or one file, up to 40 GiB. A link may point at anything the job can download inside its sandbox.

## Can I use it without the website?

Yes. The command line signs in through the website once, then runs, follows and downloads from your terminal. The API is the same one the website uses, called with an API key from your Account page. See the [Command line](/docs/cli/), [Python SDK](/docs/sdk/) and [API](/docs/api/) references.

## Why do I need an invite code?

{{product}} is in its pilot, so access is by invite. Ask the person who invited you; a code works once.

## Something went wrong. Can I get my money back?

Report a problem with a session from its page within 7 days of its end. A person reads it, and may refund some or all of what you paid, taken from our share first. Time lost to a host dropping out is refunded without a report.

## How do hosts get paid?

A host keeps 80% of what renters pay for their sessions, and we keep 20%. Payouts start with the paid pilot; until then, earnings are counted but not paid out.

## Can I choose which GPU I get?

Yes. You see each GPU that's online, with its memory, speed, reliability, internet and price, and you get exactly the one you pick, at the price you saw. If someone rents it first, we tell you and show you others; we never swap it without asking. You see the hardware, never whose it is.

## Which GPUs can I get?

GPUs with 4, 6, 8, 12, 16 and 24 GB of memory. On the 4 and 6 GB ones, part of the memory is used by the laptop itself. [What each can run](/gpus/) lists the usual cards, with what each class typically manages.
