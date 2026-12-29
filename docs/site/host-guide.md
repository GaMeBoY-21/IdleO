---
title: Host guide
description: What hosting asks of you, how your laptop will be protected, and how you add a laptop, set a price and pause.
order: 6
path: /docs/hosting/
---

A **host** is a person with an NVIDIA gaming laptop or desktop (4 GB of graphics memory or more) who rents out the hours they aren't using it. You set the price; renters run their own jobs on your GPU; you keep 80% of what they pay. (Payouts start with the paid pilot. Until then, earnings are counted but not paid out.) The [Earn page](/earn/) has an earnings estimate you can play with.

## What you need

- A Windows version that still gets security updates; the app checks yours
- An NVIDIA GTX 16 series or any RTX card, with 4 GB or more
- Plugged in, with an internet connection that stays on
- Free disk: you choose how much to keep for yourself (10 to 500 GB, 20 by default); a renter's files are only put on a laptop with room for them beyond that. Setup also picks how much renters' jobs may use in all, a quarter of what's free (40 to 200 GB), and shows it before installing
- 16 GB of memory to get code and fine-tuning jobs, which are what renters mostly bring. Windows gives the side jobs run in half your memory, so a laptop with 8 GB can host but is offered very little

## If your card has 4 or 6 GB

It's welcome. It fits fewer of the jobs renters bring (fine-tuning a model, for one, needs 8 GB), so expect fewer sessions and less for each hour. We suggest ₹2.40 to ₹4.20 an hour for a 4 GB card and ₹3.60 to ₹6.60 for a 6 GB one, against ₹4.80 to ₹8.40 for 8 GB; the price is yours to set. These are prices to ask, not earnings we promise.

Cards older than the GTX 16 series can't host, whatever their memory: the software renters' jobs use no longer supports them. The app checks your card before it installs anything, and says so if it can't host.

## How your laptop will be protected

Hosting is by invite for now, and opens to everyone after our safety tests on real Windows laptops. These are the protections it will have:

- **Nothing at your home exposed.** The program on your laptop will call out to us; nothing will connect in to it.
- **A sandbox.** A renter's job will run in a sandbox as a plain user, with a read-only system, none of your folders mounted, no special privileges, and no access to your home network. It will get its own encrypted disk, erased afterwards, and only the few system calls real jobs need.
- **A short lease.** Work will run only while your laptop and our servers are in touch: the lease is renewed every 30 seconds and lasts 2 minutes. If contact is lost, the work stops.
- **What each of you sees.** Renters pick a GPU from a list, so they see your laptop's hardware: its GPU, how fast it is, its processor, memory and how much of it a job gets, free disk, internet speed, how reliable it has been, its price and its rating. They see its country too, but only when at least 3 laptops in that country are listed. They never see your name, username, email, city, address or internet address, and we won't tell you who rented your laptop, or show you their files or settings. You'll see that a session ran, which service it was, how long, what it earned, and whether it could use the internet. The laptop is yours, so its administrator could look inside a running job. The [host terms](/host-terms/) say not to, and we tell renters it's possible.

### No sandbox is perfect

A job is somebody else's program, using your GPU through Windows and its Linux layer. A flaw in Windows, the NVIDIA driver or the sandbox could let a job out, and then it could reach what's on the laptop.

What's built in against it: the app checks the sandbox's locks before jobs start; a renter's own image is checked before it reaches a laptop; the GPU's memory is cleared between sessions; a job that runs software we don't allow is stopped; and we attack the sandbox ourselves whenever we change it.

What you can do: keep Windows and the NVIDIA driver up to date, and don't host on a laptop with anything on it you couldn't bear to lose or have read.

## Add a laptop

1. Sign in and open the host site, then **Add a laptop**.
2. Download the {{product}} app for Windows and open it. It sets everything up by itself.
3. The app opens a page in your browser: **Link this laptop to your account?** It shows your laptop as the app described it. Check that it is yours, give it a name, look at the price (already filled in from what others with your GPU charge, and yours to change) and press **Approve and start earning**. There is no code to copy.
4. New laptops are checked before they go live; an operator activates yours once it has passed, and its page shows it live.

### Windows will warn you: check the file first

The app isn't signed with a publisher's certificate yet, so Windows doesn't know who made it and may say **Windows protected your PC**. Hosting is by invite, so only go on if we invited you:

1. Before you open the file, open PowerShell and run `Get-FileHash $HOME\Downloads\{{product}}-Setup.exe`.
2. Compare the result with the SHA-256 for {{product}}-Setup.exe on the [releases page](/releases/).
3. If they match, open it, press **More info**, then **Run anyway**. If they don't, delete the file and tell us.

Once the app is signed, Windows may still warn about the first releases, until enough people have downloaded them. The same check works then.

A developer can link a laptop from a terminal with `idleo-agent link`, which opens the same page.

## Your price and limits

- You set the price of an hour, and a renter is charged by the minute. In rupees it moves ₹0.60 an hour at a time. The page shows the range other hosts with the same GPU ask, or the usual range for a GPU like yours while there are too few of them to show one.
- You keep 80% of what a session is charged, and we keep 20%. A share is worked out to the paisa; what's left over below a paisa is added to your laptop's next job, so short jobs don't lose it.
- You can set the temperature the laptop pauses above (60 to 95 °C) and how much disk to keep free.
- A laptop runs one session at a time.
- You're paid for the minutes that both your laptop's app and our server saw. That's the agreed way of counting time, not proof of what the GPU worked out, so if your laptop's results look wrong we may stop new jobs and hold what you haven't been paid yet while a person looks. If the laptop goes offline, or you come back to it, the renter isn't charged for minutes after the job's last checkpoint, so you don't earn them.

## Pause, resume, remove

- **Pause** stops new sessions: until a time within 7 days, or until you resume. A session already running finishes.
- **Remove** takes the laptop away for good. It can't be removed while it runs a session.

## What you see

Your earnings today, this week, this month and in all, with the hours rented, and how busy your GPU was over the last 30 days. A statement of what was paid out, for a month or a financial year, as PDF or CSV. For each laptop: its state in words, its temperature and use, what it earned this week, the sessions it ran, what each was charged, our fee and your share, and any rating (shown once at least 5 renters have rated; never who rated or what they wrote). If a renter reports a problem with a session, that session's earnings are held back from payout until it is decided; a refund comes out of our share first.
