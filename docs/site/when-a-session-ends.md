---
title: When a session ends
description: What each way a session can end costs you, what comes back by itself, and how to report a problem.
order: 9
path: /docs/when-a-session-ends/
---

You're charged for the minutes your job ran, never for the wait before it. A minute counts when both the {{product}} app on the laptop and our server saw it. The hold is released however a session ends, and only the minutes charged leave your credit.

## What each ending costs

| How it ended | What you're charged | What comes back by itself |
| --- | --- | --- |
| **It never started:** nobody took it, the laptop didn't start it in time, an input or the image couldn't be downloaded, or you cancelled | Nothing | The whole hold |
| **The laptop went offline, or its owner came back** | Minutes up to your job's last checkpoint. With no checkpoint, nothing for that laptop | Anything already charged for later minutes |
| **Your code failed** | The minutes it ran | Nothing |
| **It ran out of memory,** or filled its disk | The minutes it ran | Nothing |
| **It reached the longest time you allowed** | The minutes it ran | Nothing |
| **Your credit ran out, or it reached your spending cap** | The minutes it ran, never past the cap or your credit | Nothing |
| **You stopped it** | The minutes until it stopped | Nothing |
| **We stopped it** | The minutes it ran | Nothing. If we stopped it for software that isn't allowed and then find we were wrong, all of it |
| **Our side failed after your job had started,** for example its outputs couldn't be saved | The minutes it ran | Nothing by itself: report it |

## What you keep

- **Outputs** are everything your job wrote to its outputs folder. When it finishes by itself, with exit code 0, all of it is saved.
- **If it fails, runs out of time or is stopped,** we save what's in that folder, the smallest files first, for as long as there is time: up to 5 minutes after a failure, and about a minute after a stop. Files may be missing, or cut off where your job stopped writing. The log says what was saved. The minutes this takes are charged like any other.
- **Nothing is saved from the outputs folder** when the laptop is lost, when you stop a session at once (`--no-checkpoint`), or when we stop it.
- **Logs** and outputs are kept for 30 days after the session ends.
- **Checkpoints** are for the same session to carry on after losing its laptop. A new session, **Run again** included, starts from the beginning. If you chose never to run it twice, you can download the last checkpoint for 7 days.

## When the laptop is lost

Unless you chose never to run it twice, the session moves to a similar GPU at the same price or less.

- **With a checkpoint,** it carries on from there. You pay up to the checkpoint, then from it.
- **Without one,** it starts again only if starting again does no harm: a service that says so, or your own code where you chose **Start again**. The first try costs nothing, and you pay for the new one from its start.
- **Otherwise** it ends, and you pay nothing for that laptop.

It ends if no similar GPU is free within 10 minutes, or once it has lost 3 laptops. Fine-tune saves checkpoints by itself. Your own code or image has to: see [Writing a job](/docs/writing-a-job/).

## If your image wouldn't download

The download is never charged, and it has 20 minutes. Try again, or make the image smaller by bringing models and data as inputs.

## Report a problem

Open the session and choose **Report a problem**, within 7 days of its end. Do it too when the time looks right and the results don't: minutes are counted, not proof of what the GPU worked out. You can report each session once. A person reads it, looks at what both sides recorded, and may give back some or all of what you paid. We answer in the app and by email. What we give back goes to your credit and doesn't expire.

If we stopped a session or acted on your account and you think that's wrong, [write to us](/contact/).
