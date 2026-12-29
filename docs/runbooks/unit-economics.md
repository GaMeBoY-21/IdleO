# Do we earn anything?

Console, Money, Unit economics (ADR 0100). Choose a period; the last 30 days are shown to begin with. Download CSV saves the lines.

## Reading it

- **Renters paid** is credit they bought. **Free credit used** is shown beside it and is never income: a session paid with free credit costs us the host's share and everything else, and brings nothing.
- **Left** is what renters paid, less the hosts' share, storage, email, payment fees and the GST we owe on free credit (once there's a GSTIN, a session paid with free credit still owes its 18%, and no one paid it to us). **Costs no session pays** (payouts, UPI and PAN checks, other emails) are taken off below it.
- What we **count** comes from our own records: files kept, emails queued, payouts sent, checks made. What we **assume** is the price of each, at the bottom, with who typed it and when.
- Payment fees use the rate Razorpay actually kept once settlements are matched; until then, the typed one.
- A session charged in another currency than rupees is left out, and the page says how many.

## Every month

1. Under Fixed costs, add each bill: the server, the domain, and each paid tool (RazorpayX's monthly plan is one). The latest month typed is the one used.
2. Set an item to 0 to take it off.
3. Check the typed prices against the month's invoices; change any that moved. The new price applies to past periods too.

## The GPU-hours that pay the fixed costs

The month's fixed costs divided by what an hour left in the period chosen, at its mix of cards and services. If an hour left nothing, no number of hours pays them: look at which cards and services lose, under By GPU model and By service.
