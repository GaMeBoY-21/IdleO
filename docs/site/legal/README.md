# Legal pages

One folder for each set of legal texts (ADR 0066), named as `legal.texts` in the control plane's settings names it: `in` is India's. A country uses the set its market says.

A set has four pages, each a lawyer's text in Markdown: `terms.md`, `privacy.md`, `host-terms.md` and `refunds.md`. A page with no file says "Being drafted." and invents nothing. India's are at `/terms/`, `/privacy/`, `/host-terms/` and `/refunds/`; another set's are in its own folder, `/legal/eu/terms/`.

A text writes the product's name as `{{product}}`, and who holds our server and in which city as `{{server-company}}` and `{{server-city}}`: the build fills those in from `IDLEO_SERVER_PROVIDER` in `deploy/domain.env` (ADR 0080), so the privacy notice names the company that really has it. Changing the provider changes what the notice says. LEGAL(confirm): whether people must be told or asked again, beside the version.

To put a lawyer's text in force: add its file here, and in the same commit set its version in `legal.texts.<set>` to the lawyer's own, without "draft" in it. Everyone in those countries is then asked to accept it once. While an open country's version still says "draft", production refuses to start.

India's are the invite-only pilot's own (ADR 0070): short and plain, written for a free pilot with no money in or out, version `pilot-2026-12`, each starting with its version. They change before paying or payouts open: a lawyer's text replaces each, with a new version.

LEGAL(confirm), India's host terms: what a job reaches on the host's internet (ADR 0081) was added to "Leave the sandbox alone" in `pilot-2026-12` before the pilot opened, without a new version. Whether a lawyer's text must say more about traffic from the host's connection (the sites a renter adds, which the host isn't told), and who answers for it.

LEGAL(confirm), India's privacy notice and terms: what the other side of a conversation can see (delivered, seen, typing, online), how to turn it off, and that edited and deleted messages are kept for reports (ADR 0082) was added in `pilot-2026-12` before the pilot opened, without a new version.

LEGAL(confirm), India's terms, host terms and privacy notice: facts corrected in `pilot-2026-12` with the product owner's yes, without a new version: the cards that host (GTX 16 series or RTX), that somebody with administrator rights on the machine could look at a running job, the least upload a job may use (5 Mbit/s), how a data download really arrives, and the retention periods the notice had left out (docs/reference/personal-data-map.md "Retention rules").

LEGAL(confirm), India's privacy notice and host terms: renters now see each listed laptop's hardware, its measured figures and, where at least 3 laptops share it, its country (ADR 0087), never whose it is. The host guide says so, and the notice's own words, with what we keep when someone asks to be told a GPU is free, were added in `pilot-2026-12` with the product owner's yes, without a new version.

LEGAL(confirm), India's terms and host terms: that minutes are counted, not proof of what a GPU calculated; that no sandbox is perfect; and that we may check a machine with jobs of our own and hold its unpaid earnings when a check fails, until a person decides (ADR 0093), were added in `pilot-2026-12` with the product owner's yes, before the pilot opened and without a new version.

LEGAL(confirm), India's privacy notice: that a host's laptop keeps a day-by-day history of its temperature, power and speed (90 days), and the electricity price a host types (ADR 0107), were added in `pilot-2026-12` without a new version.
