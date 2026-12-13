# 0070. An invite-only pilot on free credit

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

Production goes online on one server (ADR 0069) before there is a company, a payment partner's live keys, a lawyer's texts or a code-signing certificate. The product owner wants its first one or two months to be a pilot: invited friends, on free credit, with no money in or out, and hosts' earnings recorded and paid later.

Three rules stood in the way. The console wouldn't open a country for renting while Razorpay's keys weren't set, or for hosting while RazorpayX's weren't (ADR 0066's `MarketRequirement`), so a country closed in an emergency could never open again. Production refused to start with India open on draft texts (`OpenMarketsGuard`). And preflight's list of what to set up still assumed the full service.

## Decision

**A country may open while its provider has no keys, only with what needs those keys paused.** For renting, top-ups (`topups`) must be paused; for hosting, payouts (`payouts.send`). Neither can run again until that provider's keys are set: billing and payouts each check it (`ResumeRequirement`), and the flags module asks before a flag runs again, whether an admin asked, another approved, or its time was up (it then stays paused, and the console says why in place of **Run again**). The console says plainly what's off beside the country: "Free credit only · payouts off". This is a money rule, decided by the product owner, with a unit test for each side.

**What people see.** A held flag isn't an outage, so the public status lists it under `held`, not `paused`, and no banner warns about it. The renter's Credit page says everyone runs on free credit and adding money opens later; the host's Earnings and Payouts say earnings are recorded as they're earned and paid out later.

**Pilot mode, one setting.** `IDLEO_PILOT=true` in `deploy/clusters/production/server.env`:

- the database starts with top-ups and payouts paused (migration V120, a Flyway placeholder read once, when the database is made);
- the sites are built without phone sign-in (`IDLEO_PHONE_SIGN_IN=off`), on the sign-in screen and in Ways in;
- preflight names what it doesn't need: Razorpay, RazorpayX, phone sign-in and a code-signing certificate.

Sign-up is invite-only, as production always is (`identity.invite-only`, held by `ProductionSettingsGuard`).

**The pilot's own texts.** India's terms, privacy notice, host terms and refund policy are short, honest texts for the pilot, version `pilot-2026-12`: an invite-only free pilot, what we keep and why, how to delete it, earnings paid later, and the grievance officer as the contact. They aren't drafts, so the check that refuses draft texts stays as it is. The officer's name and address come from production's settings at run time, never from the texts.

**What the texts promise, the service does.**

- **Complaints:** acknowledged at once by email and resolved within 15 days, as India's IT Rules ask of a grievance; `legal.support.response-due` is 15 days and can't be set longer (it was 28, the GDPR's month), the shortest any law gives.
- **A nominee:** someone to use a person's rights if they die or can't (section 14 of the DPDP Act), named by writing to the grievance officer and kept as a pinned note on the person's record, which lasts as long as the account and is in their download.
- **Processing outside India:** Firebase, Resend, Cloudflare and Grafana Cloud may process data outside India, which the notice says.
- **Logs for CERT-In:** the server in Bengaluru keeps its system journal and every pod's output, Traefik's access log among them (each request's time, client address, host, method and status; never the path, a query or a header), for 180 days under `/var/log/idleo/` (`infra/server/keep-logs.py`, each minute), and the Kubernetes audit log for 180 days by k3s's own rotation. They never leave the server, so the free plans' limits don't apply; Grafana Cloud's 14 days stay as they are. The database logs errors without their details, which could quote a value.

## Alternatives considered

- **Test keys in production, so the providers count as set up.** Production refuses Razorpay's test keys on purpose (ADR 0039): a renter could pay into a test account. Rejected.
- **A pilot exception in the readiness rule, without the flags.** Nothing would then stop someone running top-ups again with no one to take the money. The flags are what the code already enforces on the server, so the rule leans on them.
- **Launching closed and waiting for a lawyer.** `launch.sh --closed` still exists, but the pilot needs no lawyer to be honest about what it is; waiting would only delay it.
- **Hiding the flags from the public status entirely.** The website's status line and the app's banner would then also miss a real pause of the same flag after the keys are set; `held` keeps the two apart.

## Consequences

- The pilot ends with going-live-payments.md: the providers' live keys, a lawyer's texts with new versions (everyone accepts them once), phone sign-in set up, `IDLEO_PILOT=false`, then top-ups and payouts run again from the console.
- Earnings recorded in the pilot are a promise: the host terms say they're paid out once payouts open, and that hosts are told what happens to them before the pilot ends, if it ends first.
- A pilot database keeps its paused flags even if `IDLEO_PILOT` changes later; the setting only changes the next builds and preflight.
- The pilot texts are not a lawyer's. LEGAL(confirm) before anything is charged or paid.
