# A recycled phone number

Carriers give a number nobody uses to someone new. So when a phone sign-in reaches an account that hasn't been used for 90 days, the account is checked once (ADR 0068):

- **With a verified email**, the person signs in once with a code sent to that email (their password isn't enough), and that's the end of it. You do nothing.
- **Without one**, the phone sign-in carries on, but top-ups, payouts and changes to the ways in wait for you. It's in the inbox as "Check who has this account's phone number", due within two days.

## Decide

1. Open **People and hosts → Number checks**. It shows the account, the number's last digits and when the check began.
2. Find out whether the person on the phone is the account's owner. Ask them through a ticket about the account: what they rented or hosted, roughly when, which laptop, a top-up's amount. Never read out anything from the account for them to confirm.
3. **It's theirs** clears the check: their top-ups, payouts and ways in carry on. Write how you know.
4. **Not theirs** refuses the number: every sign-in to the account ends, the API keys made since the check began are revoked, and that number can't sign in to the account again. The account's other ways in still work. Write why.

Both go in the audit log and the account's security log. A refusal you got wrong is undone with **It's theirs** on the same row (show **Refused**).

## Afterwards

The new holder of a refused number sees "This number can't sign in to this account". If they say they're a new customer, they sign up with Google or their email; the number stays tied to the old account until its owner removes it.
