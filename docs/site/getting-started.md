---
title: Getting started
description: Sign in, pick a GPU, bring your code, and download what it made.
order: 1
path: /docs/
---

{{product}} rents you a gaming GPU by the minute. **We provide the GPU. You bring your own model, data and code.** This page takes you from a new account to your first results.

## 1. Sign in

[Sign in]({{app}}/sign-in/) with Google or your email. The first time, we email you a 6-digit code, and then you can choose a password for next time. While {{product}} is in its pilot it is invite-only, so the first time you sign in it asks for an invite code from the person who invited you. A code works once.

## 2. Pick a GPU

**GPUs** lists every GPU that's online now. Each is someone's own laptop or desktop, with its memory, its price an hour, how fast it is, how reliable it has been and how quick its internet is. Compare up to three side by side, or open one to see everything we know about it. A figure nobody has measured or reported yet says so.

If you already know what you want to run, start from it on Home: you then see only the GPUs that can run it.

If none is free, we can tell you once, by email and in the app, when one with the memory and price you want is.

## 3. Bring your code

Press **Rent**, then choose what to run. Today that is {{services}}; the [Services](/docs/services/) page says what each one takes, and you're offered only what the GPU you picked can run.

Upload a folder or a file from your laptop, up to 40 GiB. An upload starts as soon as you choose it and carries on where it stopped if you choose the same files again after a dropped connection. In the browser you needn't wait for a big one: the button says when you can rent, and your files keep going up while the laptop copies them. Keep the tab open until they're all sent. Uploads are kept in **My files** until 30 days after a session last used them, so a big model goes up once.

The laptop is its owner's, and somebody with administrator rights on it could look at your job while it runs. Don't send anything confidential: [who can see my files](/docs/faq/#who-can-see-my-files-and-results).

## 4. Rent it

The GPU you picked stays in view with its price, an estimate, the hold we'll set aside (up to 30 minutes of the price) and your spending cap, the most the session may cost. Press **Rent this GPU** and it's yours, at the price you saw, charged by the minute.

Looking holds nothing, so someone else may rent it first, or its owner may change the price. We then say so and show you others. We never put another GPU in its place without asking you, and your files and answers stay as you left them.

You also choose what happens if its laptop goes offline while your job runs. A job that saves checkpoints carries on from its last one, on a similar GPU at the same price or less. For your own code that has saved none, **Start again** runs it from the beginning on another; otherwise it ends. **Never run twice** ends it in any case.

## 5. Follow it, then download

The session screen shows its state, the time it has run, what it has cost so far against the cap, and its logs. When your job finishes, download its outputs and, if you like, **Run again** with the same setup. **Stop session** ends it early: your job gets about a minute to finish up, then what's in its outputs folder is saved, if there's time, and the charging stops. [When a session ends](/docs/when-a-session-ends/) says what each ending costs.

If something went wrong, you can report a problem with a session within 7 days of its end; a person reads it and may refund part or all of what you paid.

## From a terminal or a script

The command line, `idleo`, signs in through the web app and then runs, follows and downloads from your terminal; see the [Command line](/docs/cli/) reference. It isn't a packaged download yet; for now it is built from the project's repository. From Python, or a notebook, the [Python SDK](/docs/sdk/) does the same. Other scripts can call the [API](/docs/api/) with an API key made on your Account page.

Everything you do with a session works from all three: listing the GPUs, a quote, renting one, following, stopping, downloading, rating and reporting it, your files, your own images, your credit's history and the month's usage.

Some things are only in the browser, on purpose, because an API key that leaked must not be able to do them, or because they need a person at a screen:

- **Adding credit, refunds, invoices and billing details:** payments go through the payment company's own page.
- **Making an API key and approving a new device.** Give each key only what it needs, an end date and, if it rents GPUs, a monthly limit.
- **Saving a secret for a job.** A key can choose one by its name, never read it.
- **Your account:** the Terms, what we notify you about, signing out everywhere, downloading your data, deleting your account, and appealing a decision.
- **Messages to support.**
- **Hosting:** linking a laptop, its price, payouts and your PAN. These are on the host site.

## Where next

- [What each GPU can run](/gpus/) and [what it costs](/pricing/)
- [FAQ](/docs/faq/)
- Have a gaming laptop or desktop? [Earn with your GPU](/earn/) and the [host guide](/docs/hosting/)
