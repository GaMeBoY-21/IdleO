# 0072. One policy for the services outside the cluster

- **Status:** Accepted
- **Date:** 2026-12-13

## Context

The control plane calls services it doesn't run: Razorpay and RazorpayX, object storage (R2), the mail relay, the sign-in provider (Firebase's keys and its admin API), the sanctions lists, the reference exchange rates, Stripe's API, and Grafana Cloud for telemetry. ADR 0065 gave most calls a bulkhead and a circuit breaker (`OutsideService`), after a slow service had taken every database connection with it. It wasn't written down which service has which protection, what retries what, or what a person sees while each is down. One call had no protection: the sign-in provider's keys, which Spring fetched on a request's own thread and dropped five minutes later, so a key outage of Firebase's stopped every sign-in after five minutes.

## Decision

**One policy, in the kernel's `OutsideService`, not a library beside it.** It already does what Resilience4j would: a bulkhead (`atOnce` calls at a time from an instance, a 500 ms wait for a place) and a circuit breaker (five failures in a row hold calls back for `outside-services.pause`, then one call tries). Each call sets its own timeout. Adding Resilience4j would make two implementations of one rule.

**Retries happen at the layer that can wait, never inside a call a person is waiting for.** A person's request fails at once with a `Problem`, and the person or the app tries again. Listeners are retried by the event registry (`EventPublicationRetry`): at most 8 tries, doubling from 30 s, about two hours. Scheduled jobs try again at their next turn. Nothing retries a call that isn't idempotent. The two that move money carry the provider's idempotency key, so a retry can't do it twice (ADR 0039, 0040). The one exception is fetching the sign-in keys: an idempotent GET, tried once more at once.

**Each service, and what a person sees while it's down:**

| Service | Protection | While it's down | Proven by |
| --- | --- | --- | --- |
| Sign-in keys (Firebase) | `ProviderKeys`: fetched every 5 minutes, the last good set kept a day after the last fetch that worked, one retry, 2 s to connect and 5 s to answer | Sign-in goes on with the last keys. `SignInKeysStale` pages after an hour | `ProviderKeysTests` |
| Sign-in provider's admin API | `OutsideService` (`sign-in-provider`) | Deleting an erased account's sign-in waits and is tried again | `OutsideServiceTests` |
| Object storage (R2) | `OutsideService` (`storage`, `storage-credentials`) | Uploads and downloads fail with a `Problem`. A starting session waits up to 3 minutes and ends without a charge. Running sessions go on | `StorageOutageTests` |
| Mail relay (Resend) | `OutsideService` (`mail`), the event registry | Notices show in the app at once, and their emails are sent later, once each | `NotificationDeliveryTests.aMailServerThatRefusesLosesNothingAndTheRetrySendsItOnce` |
| Razorpay | `OutsideService` (`razorpay`) | A top-up can't start and says so. A payment already made is credited by its webhook or the sweep, once | `TopUpTests.aFailureAfterTheCaptureChangesNothingAndACaptureAfterAFailureIsCredited` |
| RazorpayX | `OutsideService` (`razorpayx`) | A payout waits, created, and is sent once. A payout of unknown fate is asked about, never sent twice | `PayoutsTests.aPayoutRazorpayXRefusesComesBackAtOnce`, `PausedPayoutsTests.aPausedPayoutWaitsCreatedAndIsSentOncePayoutsRunAgain` |
| PAN provider | None yet: every PAN is confirmed by an admin (ADR 0040) | Verification waits in its queue, as always | — |
| Grafana Cloud | OpenTelemetry's batch exporters and Micrometer's push thread: bounded queues that drop when full, their own timeouts | Telemetry is lost while it's down. No request waits for it | Not drilled |
| Sanctions lists, exchange rates, Stripe | `OutsideService`, scheduled | The last lists and rates stay in use; `OutsideListsStale` warns | Not drilled |

The runbook for each is docs/runbooks/alerts.md, "Outside service paused", and "Sign-in keys stale" for the keys.

## Alternatives considered

- **Resilience4j for everything.** It does the same as `OutsideService`, plus retries we don't want inside a request. Moving each client over would change every call for no new behaviour.
- **Retries inside each call, with jitter.** Retrying inside a person's request adds seconds to it and multiplies the load on a service that is already failing. The event registry and the jobs already retry at their own pace.
- **The sign-in keys kept forever.** A key the provider withdrew would be trusted until a restart. A day outlasts any outage we've seen and every ID token's hour.

## Consequences

- Each new client calls `OutsideServices.service(name, atOnce)` and names its timeout, and the table above gains its row.
- **Open question:** the drills here make a service refuse. Each fails as one that answers slowly would, since every call has a timeout. A drill that makes each one hang (a fake that never answers) is still to write for Razorpay, RazorpayX and the mail relay. So is one for the sanctions lists and the exchange rates, and one for Grafana Cloud that shows a request doesn't wait on telemetry.
