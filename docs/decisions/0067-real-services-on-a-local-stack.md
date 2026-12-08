# 0067. Real services on a local stack, inside their free plans

- **Status:** Accepted
- **Date:** 2026-12-08

## Context

Production refuses every fake (`ProductionSettingsGuard`), but nobody had used the real services: a local stack ran on a fake Razorpay, a development sign-in server, a mail catcher and MinIO. The product owner decided that what he runs by hand uses the real ones, and that testing with them must cost nothing. A single job may upload 40 GB, and R2's free plan is 10 GB, so care alone isn't enough.

## Decision

- **One switch, `./start.sh --real`.** It replaces `--real-sign-in`. All the services or none: it lists every missing setting, then asks each service whether its keys work, and starts nothing until they do. One exception, payouts, below. A profile of its own, `real`, sits beside `local`.
- **Payouts are off while RazorpayX has no key here.** The product owner's account isn't activated for RazorpayX (2026-12-08). The start says so in one line, the host site says payouts aren't switched on, and nothing stands in for them. Some of RazorpayX's keys without the rest is still refused.
- **A database of its own** (`idleo-real`), with nobody made up. The fake Razorpay's payments would otherwise fail every comparison with the real one. The laptops link by approval, as a host's does.
- **The control plane enforces each free plan's limit** (`StorageFreeTier`, `FreeTierEmailSender`), counted in PostgreSQL so a restart doesn't start a day again. Outside production, R2 or Resend without its limit refuses to start; in production, the limits do.
- **Storage is our own records of uploads, and a listing for the rest.** A laptop writes with its own grant, so only a listing sees it: once a day, and every two minutes while a session runs. Over the limit, running sessions are stopped.
- **The bucket's name is fixed, `idleo-local`,** because everything in it is deleted after 7 days.
- **The tunnel leads to the webhook paths alone.** The local API isn't put on the internet (architecture rule 1).
- **The simulated jobs' note is added by the development server,** not by the app, so no build can show it.

Fakes stay in CI, the end-to-end test and plain `./start.sh`, which must run anywhere, without an account.

## Alternatives considered

- **Use whichever services have keys, and fakes for the rest.** It would be unclear what a test had proved.
- **A named tunnel with a fixed address.** It needs a domain on Cloudflare; a quick tunnel needs nothing, but its address is new at every start. Worth changing once `idleo.in` is there.
- **Cloudflare's own usage figures.** They lag, so they can't stop the next upload.

## Consequences

- The webhook addresses are pasted again at each start, until there's a domain.
- Anything else using the same Cloudflare or Resend account isn't counted.
- Watch: Razorpay doesn't say that it accepts this tunnel. Top-ups don't need the webhook; a payout's end does, or the half-hourly fetch.
- No payout has been tried against RazorpayX itself. It's on the S5 list (docs/runbooks/deploying.md, "Going live").
