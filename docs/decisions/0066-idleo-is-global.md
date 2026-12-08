# 0066. IdleO is global

- **Status:** Accepted
- **Date:** 2026-12-07

Changes ADRs 0005, 0014, 0017, 0019, 0023, 0037, 0039, 0040 and 0055.

## Context

IdleO was built for India: rupees, GST, Razorpay, PAN and India's time, each written into the code where it was used. The product owner decided that people anywhere should be able to rent and host. A country can only open once a company, a payment provider, tax registration and legal texts exist for it, and none of those exist outside India yet.

So everything that differs by country becomes a setting behind one interface, India keeps working exactly as it did, and opening a country later is configuration.

## Decision

### Countries

- **One registry, `Markets`,** has every ISO 3166-1 country: whether renting and hosting are open, its currency, who takes payments, who pays hosts, whose tax rules apply, its default language and its set of legal texts. It lives in the database, in the new `markets` module. India is open for both; every other country is off.
- **Opening takes two admins, and is refused until the country is ready.** Each module says what's missing for its part (`MarketRequirement`). Closing is immediate, as stopping always is (ADR 0051).
- **It's enforced on the server where it matters:** signing up, quoting, booking, adding credit, adding a laptop, and matching. What's running finishes and what's owed is paid.
- **An account has a country, a currency, a language and a time zone.** The person says their country when they first accept the Terms. The country their address looks like is kept as a signal for an admin, never as proof.
- **An account's currency is fixed by its first money.** A refund, a report or a chargeback can reach back to any of it, and has to find a wallet in the same currency.

### Sanctions

- **Cuba, Iran, North Korea and Syria never open.** The code and a database constraint both refuse them. A lawyer confirms the list.
- **Everyone we pay is compared with the OFAC, UN and EU lists,** read once a day from their official files: when they give their name, and again whenever a list changes. A name matches when all its words do, whatever their order, accents and case.
- **A match holds payouts and new laptops for an admin.** It never suspends anyone: names are shared.

### Money

- **`Money` is a whole number of a currency's minor units,** with ISO 4217's exponent. Arithmetic between two currencies throws. `Paise` only makes INR, for what is INR by nature: Razorpay, GST and TDS.
- **A ledger transaction balances in each of its currencies.** One with two currencies needs a recorded conversion (`billing.fx_conversions`) through `fx_clearing`, at a locked quote's rate. `Ledger.post` checks it, and so does a trigger in the database. The ledger's checks are now 21: each currency by itself, currencies meeting only in a conversion, every conversion at its quoted rate, and every settlement and its conversions booked as they were settled.
- **A price is a whole number of minor units an hour.** It was whole paise a minute. At ₹30 an hour, a minute is 0.4 of a US cent, and rounding that up to a cent would charge an American two and a half times the price. Minutes are added up in sixtieths of a minor unit, each charge is rounded up, and what the rounding paid for comes off the next one. A host's share is carried the same way. Every price from before is a multiple of 60 paise an hour, so it charges what it always did.
- **A host earns the same whoever rents.** The host sets a price in their own currency. A renter in another currency sees and pays it converted at the European Central Bank's daily reference rate plus our margin (2%, a setting), rounded up to the minor unit an hour. The booking locks the rate, and every charge, refund and give-back of the session uses it. The margin is its own revenue line, `fx_margin`.
- **No rate, no conversion.** A renter is never offered a host whose price can't be converted, and rates older than a week aren't used.
- **Two currencies are never added together.** Every total the console shows (the chart of accounts, the trial balance, the money reports, the dashboard) is one currency's, and an amount is typed and shown in its record's currency, not the admin's. India's GST and TDS files hold rupee documents only; the trial balance and the journal hold every currency, each totalled by itself.
- **Limits set in rupees** (grants, top-ups, approvals) apply in other currencies at the reference rate.

### Payments

- **One `PaymentProvider` interface, chosen by the market.** Top-ups, refunds, chargebacks, webhooks and the nightly reconciliation speak only to it. India keeps Razorpay as it was. Everywhere else is Stripe, until the company and its accountant choose; another provider is one more implementation and its webhook.
- **With Stripe, people pay on Stripe's own page** (a Checkout Session), so no card detail passes through us. Coming back only asks the server to ask Stripe; credit still needs a payment Stripe's API says is paid, for this order, amount and currency.
- **Stripe is in test mode only.** Every profile refuses a live key, and production refuses any.

- **What each provider settles to our bank is matched the same way** (`BankSettlements`, ADR 0055), item by item, with the payment, refund, chargeback or host payout we booked. Stripe pays hosts from the balance it settles from, so a transfer to a host is an item too, matched with the ledger's entry that paid them. What Stripe converted leaves `gateway_clearing` in the currency it was paid in, and goes through `fx_clearing` at Stripe's own rate. A settlement the bank sends back is taken out of `bank` until it's settled again. One made by hand in Stripe's dashboard can't be itemised, so a person explains it.

### Payouts

- **One `PayoutProvider` interface, chosen by the market.** India keeps RazorpayX, the PAN and the UPI ID as they were. Elsewhere it's Stripe Connect, in test mode only, with Express accounts.
- **Stripe checks who a host is, on its own pages.** We keep the name the host gives us, which we screen, and the id of their Stripe account. Identity papers and bank details never reach us.
- **An account is payable only when Stripe's API says so.** Its webhook, or the host coming back, only has us ask.
- **A payout outside India is a transfer to the host's Stripe account,** in their currency, with nothing kept back for tax. Stripe pays their bank.
- **Where no provider pays, nobody can list a laptop,** and the host site says so.
- **A tax number is a country, a type and a number** (`TaxIdentity`): a PAN is one kind, beside VAT numbers, EINs, ABNs and others. Each is checked against its country's shape, sealed, and shown by its last four characters. Outside India it's a business's to give, and optional. We never ask for a person's social security number: Stripe does.

### Tax on credit

- **One `TaxRules` interface, chosen by the market.** India's GST is as it was. Elsewhere Stripe Tax works the tax out from the address and tax number given on its page, and adds it to the credit.
- **That tax is never credit.** It goes straight to `sales_tax`, goes back with a refund in proportion, and isn't frozen by a chargeback. Spending the credit isn't taxed again.
- **A document outside India** is in its own currency with one named tax, and names the buyer as they told Stripe. It's a tax invoice where we're registered (`legal.tax.registrations`), and a receipt elsewhere.

### Where a renter's data goes

A booking can ask for hosts anywhere, only in the renter's country, or only in the EU. The scheduler reads each host's country and no renter is told it. The session does show the host's currency when it's converted, because both sides of a price have to be plain.

### Laws and privacy

- **One way of working meets DPDP, the GDPR, the UK's and California's law:** the shortest time any of them gives, for everyone. A privacy request or a grievance is answered within 28 days, and the server refuses to start with longer. A copy of your data is made at once; a deletion waits 7 days, and can't be set to wait more than 14.
- **Each purpose has its lawful basis written down,** in docs/reference/personal-data-map.md. A lawyer confirms them.
- **There's no cookie banner because there's nothing to ask about:** the sites store only what they need to work. We don't sell or share personal information, and the Privacy page says so.
- **The legal pages are one set per market** (docs/site/legal/): Terms, Privacy, host terms and refunds. Until a lawyer's text is there, a page says "Being drafted." Production refuses to start while an open country's texts are drafts.

### Languages and time

- **English stays in the code, and a language is one file** (`locales/<language>.json`) from each English sentence to its translation. The sites, the API's errors, emails, notices, PDFs and the Windows app all read that file, each at its last step before a person reads it. `scripts/words.py` collects the sentences.
- **Numbers, money, dates and plurals** come from `Intl`, or Java's and Windows' own, in the account's language.
- **Times are stored in UTC and shown in the account's time zone,** which starts as the browser's. A moment inside a message (`When`) is written for whoever reads it.
- **A host's week is their own.** They're paid on Monday at 10:00 in their account's time zone, and told what the week earned from Monday at 9:00. A batch is made for each moment it's payday somewhere hosts are, and a host who moves is in one batch a week whichever way they move.
- **The console is in the admin's own time zone,** with UTC a hover away. The heat maps count UTC's hours and each admin reads them as their own.
- **The books stay India's:** GST, TDS, the financial year, closing a month, and the days of the money reports, which have to add up to it. Nightly jobs run in India's night.
- **Layout uses logical sides** (start and end), so a right-to-left language needs no redesign.

### The website

- **It says "the world", and says plainly where it's open.** The home page opens on Earth at night. Rent, Pricing and Earn each say which countries are open, from the same registry the server enforces, and take an email address from everyone else, for one email the day theirs opens.
- **Prices are in the visitor's currency:** their country's as their browser suggests it, or the one they choose. The server converts them at the day's reference rate with our margin, so what's shown is what a booking would cost. The page is built with rupee figures and stays in them if the API can't be reached.

### Names that stay

Database columns and API fields are still called `…paise`. They hold minor units of the currency beside them. Renaming every one would be a contract migration of every money table and would break the released CLI and SDK, for nothing a person sees. New fields don't use the word.

## What stays out

- **Servers in other regions.** One control plane serves the world, and laptops anywhere dial in.
- **Live payments and payouts,** as before (ADR 0039, ADR 0040).

## Alternatives considered

- **A separate deployment per country:** rejected. A renter in one country couldn't book a laptop in another, which is the point.
- **Everything in US dollars:** rejected. People in India pay and are paid in rupees by law and by habit, and a wallet in someone else's currency moves under them.
- **Prices in thousandths of a minor unit a minute:** rejected. It's as exact, but nobody can read it; an hour's price is what's on the screen.
- **Converting at the rate on the day of each charge:** rejected. The renter would agree to one price and pay another.
- **A key for every sentence, with English in a file too:** rejected. About 5,700 sentences would leave the code that uses them, every one would cost bytes on every page, and the only language today is English.
- **Fuzzy matching against the sanctions lists:** not yet. It finds more misspellings and far more innocent people. A lawyer may ask for it.

## Consequences

- A country opens without a release, once its paperwork exists (docs/runbooks/markets.md).
- We hold a currency position: what renters paid in one currency for what hosts are owed in another. It's `fx_clearing`'s balance, and someone has to exchange it.
- Changing an English sentence loses its translation until `scripts/words.py` is run and someone translates it again; until then it's shown in English.
- PDFs carry every script a name or an address can be in: Inter first, then Google's Noto Sans (OFL) for each Indian script, Arabic, Hebrew, Thai, Chinese, Japanese and Korean, shaped by the JDK's text layout and embedded letter by letter. The faces are 17 MB of the jar, and another script is one more face in `control-plane/scripts/noto-fonts.sh`.
- An account that moves country after it has had money needs a new account, or help from us.
