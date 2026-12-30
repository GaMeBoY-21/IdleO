# What acts outside the database, and how it isn't lost

Every action is saved in the same transaction as the change that causes it, and sent after (CLAUDE.md, rule 3). A process killed between the two sends it when it, or another, next looks. There is no queue but the database.

| What leaves | What's saved | Retried | After the last try | Alert |
|---|---|---|---|---|
| Start, stop or refresh a session on a laptop | A row in `agentgateway.agent_commands` | Sent to the laptop's stream on a hint and by a sweep; sent again until acknowledged | An undelivered command expires; the session is matched again or ends, and nothing is charged | SessionsStuck, SessionsFailing |
| Events between modules (settlement after a session, a host's score, a notice to make) | `modulith.event_publication` | 8 tries over about two hours, doubling; one left mid-retry by a killed process is taken up after 10 minutes | Stays FAILED until someone fixes the cause and resets its tries (alerts.md, "Events failing permanently") | EventsFailingPermanently |
| Notification emails | The message, then a claim that runs out after 5 minutes | As the event that made it | As above | EmailFailing, EventsFailingPermanently |
| Support, account-deletion and export emails, admins' notices | An event publication made with the change (ADR 0026, amended) | The same 8 tries | As above | EmailFailing, EventsFailingPermanently |
| A sign-in code by email | Nothing to lose: it's sent while the person waits | They ask for another | They're told it couldn't be sent | EmailFailing |
| A top-up (money in) | The order at Razorpay is made first, then our row | Razorpay's webhooks, and the nightly reconciliation against Razorpay | A difference is kept for an admin | PaymentMismatch |
| A refund | `billing.refund_parts`, status `sending` | Every `billing.refunds.send-every`, once its row is backed up (ADR 0101), with the same receipt | It goes on until Razorpay says processed or refused; a refused one is failed and its money returned to the wallet | RefundStuck |
| A payout | `payouts.payouts`, status `created` | Every `payouts.send-every`, once its row is backed up, with the payout's id as the provider's idempotency key; Stripe is also asked for an earlier transfer first | It goes on until the provider answers; a failed one returns to the host's earnings | PayoutStuck |
| A UPI ID check at RazorpayX | A method row, `checking` | Webhooks, and a sweep that fetches it | A check that couldn't be made fails at once, and the host asks again | PayoutStuck covers money, not checks |
| Deleting someone at Firebase, and their files, at erasure | The erasure's own row | The retention job, until it succeeds | It goes on | RetentionStopped |

A provider keeps an idempotency key for a limited time (Stripe about a day; RazorpayX's is unconfirmed, docs/runbooks/going-live-payments.md), so a payout left unsent for days is looked up at the provider before anyone sends it again (payouts.md, "A payout that stays unknown").

**Tests of the gap between saving and sending:** `CommandDeliveryTests`, `EventPublicationRetryTests`, `NotificationDeliveryTests.aMailServerThatRefusesLosesNothingAndTheRetrySendsItOnce`, `SupportTests.anEmailOwedByAProcessThatWasKilledStillGoesOut`, `PayoutsTests`, `RazorpayXHangTests`, `PausedPayoutsTests`, `RefundTests`, `BackedUpTests`.
