# Opening a country

A country is open for renting, for hosting, for both or for neither (ADR 0066). India is open for both, and every other one is off, except in a production launched with `launch.sh --closed` (ADR 0069), whose database starts with every country closed: there India opens here too, once its legal texts are final. Two admins open one in the console; nothing in code changes.

## Before you open one

The console lists what's missing beside the switch (**Platform → Countries → Open**), and refuses to open the country until nothing is. All of it is decided outside the code first.

1. **A company that may trade there, and advice from an accountant.** Which company sells to people in that country decides the rest.
2. **Payments.** Stripe, or another provider, in that company's name. The keys go in the environment's SOPS Secret, never in a file or a chat.
3. **Payouts, for hosting.** Stripe Connect has to support paying people in that country. Where no provider pays, nobody can host, and the host site says so.
4. **Tax.** Registered where the law asks for it, and the registration added in Stripe Tax.
5. **Legal texts from a lawyer:** the Terms, the privacy notice, the host terms and the refund policy. The pages go in `docs/site/legal/<set>/` and their versions in `legal.texts.<set>`, in one commit, and the country uses that set. A version with "draft" in it never counts.
6. **The personal-data map, read by that lawyer:** the lawful basis of each purpose, the times we answer in, and the terms for moving data between countries (docs/reference/personal-data-map.md).
7. **An exchange rate.** The European Central Bank publishes about thirty currencies. A country whose own currency isn't one of them uses US dollars.

**Before the keys, on free credit.** A country can open before its payment or payout provider's keys are set, as India does in the pilot (ADR 0070): for renting only while top-ups are paused (**Platform → Flags → topups**), for hosting only while payouts are (**payouts.send**). The country's row then says what people go without, "Free credit only · payouts off", and neither switch can run again until that provider's keys are set: the flag says why in place of **Run again**, and a pause that was to end by itself stays on. Hosts' earnings are still recorded, and paid once payouts run.

A language isn't required: without a translation, people there read English. To add one, see [locales/README.md](../../locales/README.md).

## Open it

1. **Set what it uses:** show every country, then **Set up** beside it: its payment provider, payout provider, tax rules, language and legal texts. Only a closed country's can change, and another admin approves it.
2. **Ask to open it,** for renting or hosting. Another admin approves; with no one else to, it waits a day.
3. **Everyone who asked to be told** is emailed once, within about ten minutes, and their address is deleted.

## Close it

**Close** works at once and needs no second admin. Nobody there can sign up, add credit, book or add a laptop, and laptops there get no new sessions. What's running finishes, and what's owed is still paid.

## What can never open

Cuba, Iran, North Korea and Syria, which are under comprehensive sanctions. The console has no switch for them and the database refuses them. The list is `Sanctions.COUNTRIES` and the `markets_never_sanctioned` constraint; a lawyer confirms it, and changing it is a migration.
