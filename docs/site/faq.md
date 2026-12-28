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

## How are the minutes counted?

By two counts that must agree. The {{product}} app on the laptop reports each minute your job ran, and our own server keeps a record of when the laptop held your job. A minute is charged only when both saw it. That is the agreed way of counting time; it isn't proof of what the GPU worked out, so check your results as you would anywhere, and [report a job that looks wrong](/docs/when-a-session-ends/).

## What is the hold?

When you rent a GPU we set aside up to 30 minutes of its price from your credit. It's a hold, not a charge: it is released as your session settles, and anything not used goes back to your available credit.

## What is the spending cap?

The most a session may cost you, shown before you rent. When it is reached, the session is stopped. What's in its outputs folder is saved if there's time, but the job isn't finished, so leave some room. A session never takes your credit below zero.

## What if the host's laptop goes offline?

Unless you chose never to run it twice, the session moves to a similar GPU at the same price or less. What it does there depends on your job:

- **Fine-tune your model** saves checkpoints and carries on from the last one by itself.
- **Your own code or image** carries on only if it saves checkpoints and loads the last one when it starts. [Writing a job](/docs/writing-a-job/) shows how.
- **A job that has saved none** starts again from the beginning only if you chose **Start again** (or it is a service that says doing so is harmless). Otherwise it ends.

You pay for minutes up to the last checkpoint. Minutes after it aren't charged, and any already charged are given back. A job that saved no checkpoint pays nothing for that laptop, then, if it starts again, pays for the new run from its start. If you chose never to run it twice, it ends there, and you can download the last checkpoint for 7 days if it saved one.

[When a session ends](/docs/when-a-session-ends/) has every other case.

## Who can see my files and results?

You can, and to run your job the laptop has to have them too.

{{who-can-see}}

We keep your files too, to give them to your job and its results to you. Your uploads are kept in My files until 30 days after a session last used them, and you can delete them yourself at any time.

## Is it safe to run my code on a stranger's laptop?

Hosting is by invite for now, and opens to everyone after our safety tests on real Windows laptops. Your job will run in a sandbox: a plain user, a read-only system, no host folders mounted, no special privileges, and the host's home network blocked. That protects the host from your job, as well as we know how: no sandbox is perfect. It doesn't hide your job from the host: see [who can see my files](#who-can-see-my-files-and-results).

## How big can my uploads be?

A folder of up to 1,000 files, or one file, up to 40 GiB. A link may point at anything the job can download inside its sandbox.

## Can I use it without the website?

Yes. The command line signs in through the website once, then runs, follows and downloads from your terminal. The API is the same one the website uses, called with an API key from your Account page. See the [Command line](/docs/cli/), [Python SDK](/docs/sdk/) and [API](/docs/api/) references.

## Why do I need an invite code?

{{product}} is in its pilot, so access is by invite. Ask the person who invited you; a code works once.

## Something went wrong. Can I get my money back?

Report a problem with a session from its page within 7 days of its end. A person reads it, and may refund some or all of what you paid, taken from our share first. Time lost to a host dropping out is refunded without a report. [When a session ends](/docs/when-a-session-ends/) says what each ending costs.

## How do hosts get paid?

A host keeps 80% of what renters pay for their sessions, and we keep 20%. Payouts start with the paid pilot; until then, earnings are counted but not paid out.

## Can I choose which GPU I get?

Yes. You see each GPU that's online, with its memory, speed, reliability, internet and price, and you get exactly the one you pick, at the price you saw. If someone rents it first, we tell you and show you others; we never swap it without asking. You see the hardware, never whose it is.

## Which GPUs can I get?

NVIDIA GTX 16 series or any RTX cards, with 4 GB or more: 4, 6, 8, 12, 16 and 24 GB of memory. On the 4 and 6 GB ones, part of the memory is used by the laptop itself. [What each can run](/gpus/) lists the usual cards, with what each class typically manages.
