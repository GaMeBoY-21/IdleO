# web

The web app's sites (ADR 0058), one workspace built once per site: the renter app (app.idleo.in: sign-in, Home, booking a GPU, a session live, all sessions, files and credit), the host site (host.idleo.in: a host's laptops, their prices, earnings and payouts) and the admin site (admin.idleo.in: the console at `/admin/`, ADR 0027). The public website (idleo.in) is a build of its own too ("The public site" below).

## The sites

`src/sites/sites.ts` lists them, and `src/sites/<site>/` is each one's: its routes (`routes.tsx`), its screen list (`screens.ts`), its bars and account sections (`site.ts`; the admin site has none, as the console draws its own frame). `vite.config.ts` builds one at a time (`IDLEO_WEB_SITE=app|host|admin`) with `@site` pointing at its folder; `pnpm build` builds each into its own folder (`dist/`, `dist-host/`, `dist-admin/`). Each has its own pages, Content Security Policy, `headers.json`, redirects and budgets. `scripts/site-modules.ts` (in `pnpm size`) fails a build holding another site's code (`OWNED` says whose is whose), `scripts/first-load.ts` a first load that does, and `scripts/dev-deps.ts` one whose lazily loaded chunks hold a package its development server doesn't optimise up front. The renter app redirects its old hosting addresses to the host site's, and its old console addresses to the admin site's, query and all (`src/sites/host/paths.ts`, `src/sites/admin/paths.ts`). Each build also writes Cloudflare Pages' `_headers` and `_redirects` from the same rules (`scripts/pages-config.ts`).

| Host site path | Screen |
| --- | --- |
| `/` | Home: the earnings (this week, pending, the next payout, 8 weeks), each laptop, the demand for its GPU, its score, the last payouts, a new host's checklist, Help |
| `/laptops/`, `/laptop/?id=…`, `/laptop/price/?id=…`, `/sessions/?id=…` | Every laptop; one laptop; its price and limits; the sessions it ran |
| `/earnings/`, `/payouts/`, `/payout-details/` | Earnings and 8 weeks of them; payouts, their TDS and the statement; the PAN and UPI ID payouts go to |
| `/add/`, `/link/<id>/`, `/help/` | Adding a laptop; approving its link; the Windows app, troubleshooting and the notices |

## The screens

| Path | Screen |
| --- | --- |
| `/` | Home: starting a session, credit and this month, the recent sessions (a live one first), and the code snippet |
| `/browse/` | GPUs: every GPU online the renter may rent, as cards or a table, sorted and filtered (the address holds it all); `?id=…` one GPU, `?view=compare&compare=…` up to three side by side. `&service=…&template=…&from=…` carry what the renter wants to run, and only the GPUs that can run it are shown. `/book/` redirects here (`src/sites/app/paths.ts`) |
| `/start/?gpu=…` | Renting that GPU: what to run on it, then that template's questions, the budget, Advanced and "Rent this GPU", with the GPU and its price in view (web/DESIGN.md "Workspace"); Run again adds `&from=<session id>` |
| `/files/` | My files: the renter's uploads, to use again or delete |
| `/session/?id=…` | One session, following its state: starting on its GPU, running (timer, cost against the cap, the GPU's use and temperature, checkpoint, logs), then done with its outputs, or why it ended |
| `/sessions/` | All sessions, active or ended (`?show=ended`), a page at a time |
| `/credit/` | Credit and its history |
| Every screen of every site | One of the six patterns of web/DESIGN.md ("The six patterns"): Reading, Settings, Forms, Lists, Overview, Workspace |
| The website: `/`, `/pricing/`, `/gpus/`, `/earn/`, `/docs/…`, `/terms/`, `/privacy/`, `/contact/` | Not the app: the website (ADR 0029) is its own build at its own address, loading none of the app's code; see "The public site" below |
| `/welcome/`, `/sign-in/` | A new account's first screen; sign-in |
| `/admin/…` | The admin console (ADR 0027, docs/runbooks/admin.md), on the admin site alone (admin.idleo.in; the renter app's old `/admin/` addresses redirect there): its frame one chunk and each screen another, and none of it in the other sites' builds. Setting up the authenticator and the code check, then Dashboard, Users, Hosts, Sessions, Review queue, Money, Invites and the Audit log (`/admin/users/?id=…` and the like open one record). Every action asks why in one sheet. Anyone who isn't an admin sees "We can't find that page" |

How they're built, in short:
- **What renting asks is generated** from the template in the catalog (`src/features/book/steps.ts`, `params.ts`), never written per service.
- **Session state lives only in the query cache.** The session screen's event stream (`src/api/useLiveSession.ts`) and the lists' polling write it there (`writeSession`); it polls only while the stream is down.
- **Uploads go straight to storage** in parts (`src/features/upload/upload.ts`), a folder of files or one, each part's ETag remembered in IndexedDB so the same files chosen again carry on where they stopped (`upload-resume.ts`); the build needs storage's origin for its Content Security Policy (`VITE_STORAGE_URL`).
- **Every problem type and every way a session can end has words:** `src/lib/problems.ts` (checked against `../api/problems.json`) and `src/lib/labels.ts` (checked against the control plane's and the agent's sources).

- **The design language:** [DESIGN.md](DESIGN.md). Every screen is checked against it.
- **The stack and why:** [ADR 0018](../docs/decisions/0018-web-app-foundations.md).

In short: Vite, React and TypeScript, built to static files that any host or CDN serves. Tailwind sits over our design tokens, with Radix primitives for components. TanStack Query and typed calls from [api/openapi.yaml](../api/openapi.yaml) handle data. Sign-in goes through one adapter: Firebase in production, the local sign-in server for local runs and tests.

## Run it against the local stack

You need Node 24.21.0 (`.node-version`) and pnpm 12.10.1 (corepack, or `npm i -g pnpm@12.10.1`).

1. **Start the stack** from the repository root:
   ```
   scripts/e2e/agent-online.sh --keep-running
   ```
   That's PostgreSQL, Valkey, MinIO, the development sign-in server and the control plane. Its `local` profile lets `http://localhost:3000` call the API.
2. **Set up the web app** in `web/`:
   ```
   cp env.local.example .env.local
   pnpm install
   pnpm dev
   ```
3. **Open http://localhost:3000** and sign in with any `@example.com` address: its code arrives in Mailpit (http://localhost:8025).
   - The address's local part is the user, the same user a `client_credentials` token with that `client_id` gets. That's how to give yourself credit with the `grant-credits` operator command (docs/runbooks/granting-credits.md).
   - A password works here too, kept as a hash in this browser's cookie for these invented addresses (`src/auth/oidc.ts`).
   - "Continue with Google" signs in `local-google@example.com`.

A production build needs Firebase's settings (`VITE_AUTH=firebase`, `VITE_FIREBASE_API_KEY`, `VITE_FIREBASE_AUTH_DOMAIN`, `VITE_FIREBASE_PROJECT_ID`), storage's origin for uploads (`VITE_STORAGE_URL`, R2's endpoint) and `IDLEO_DEPLOYMENT=production`. `IDLEO_PASSWORD_SIGN_IN=off` leaves passwords out (ADR 0084), as `IDLEO_PHONE_SIGN_IN=off` leaves out phones. The build refuses the local sign-in adapter outside `IDLEO_DEPLOYMENT=local`, and refuses an API or storage that isn't https.

## Scripts

| Command | What it does |
| --- | --- |
| `pnpm dev` | The development server on :3000 |
| `pnpm build` | Type check, then for each site (`scripts/build-sites.ts`; `IDLEO_WEB_SITES` picks): build `dist/`, `dist-host/` or `dist-admin/`, pre-render each screen's first frame, write the CSP into every page and the host's rules (`headers.json`, `redirects.json`, `rewrites.json`, Pages' `_headers` and `_redirects`) |
| `pnpm serve`, `pnpm serve:host`, `pnpm serve:admin` | Serve `dist/` (:3000), `dist-host/` (:3003) or `dist-admin/` (:3004) as a host should: its headers, redirects, compression, caching (`IDLEO_DIST`, `PORT`) |
| `pnpm dev`, `pnpm dev:host`, `pnpm dev:admin` | The development server of the renter app (:3000), the host site (:3003) or the admin site (:3004), each with its own dependency cache (`node_modules/.vite-<site>`) and its lazily loaded packages optimised up front (`lazyDeps`, `src/sites/sites.ts`) |
| `pnpm typecheck` | `tsc` in strict mode, after regenerating the API types from `../api/openapi.yaml` and the theme from the tokens |
| `pnpm lint` | ESLint (jsx-a11y strict, the design-token rule, sign-in SDKs only in `src/auth/`) and Prettier |
| `pnpm test` | Vitest: units and components |
| `pnpm build:site` | The public pages alone: their style sheet and scripts (`vite.site.config.ts`), the module that draws them, then `scripts/build-site.ts` writes them, `sitemap.xml` and `robots.txt` into `dist/` (`pnpm build` runs it last) |
| `pnpm size` | Each site's first-load JavaScript budget, on `dist/`, `dist-host/` and `dist-admin/` (or `IDLEO_DIST`'s), that no build holds another site's code, then the public pages' first-load budget |
| `pnpm e2e` | Playwright: every screen and state, and the journeys; needs the stack and `pnpm serve` |
| `pnpm lighthouse` | The performance and accessibility budgets on sign-in, Home, Book, the session screen, the host site's home and one laptop (on the host site's address), the 10 MiB log test, then `lhci assert` |
| `pnpm screenshots <group…>` | What isn't a web page, as pictures, into `../private/screens/<date>/<group>/`: `windows-setup` (the setup window's every screen at 720 × 520, from `agent/setup/dev/preview.js`), `emails` and `pdfs` (the control plane's sample tests), `tray` (the tray's icons), and `sheet`, all of them on one page `../private/screens/<date>/index.html`. The web's screens are `pnpm ui-review`'s |
| `pnpm ui-review` | The UI review (below): every screen of every site in each state, at five widths and both themes, into `../private/ui-review/<date>/` |
| `node e2e/sweep/build.ts && node e2e/sweep/run.ts` | The sweep (below): everything on every page pressed, and what it found, as text, into `../private/sweep/<date>/` |
| `pnpm brand-assets` | Draws the icons (`apple-touch-icon.png`, `icon-192.png`, `icon-512.png`, `favicon.ico`) and the share picture (`og-image.png`) into `public/` from `public/icon.svg`; the output is committed |

CI runs all of them: `.github/workflows/web.yml`, and `scripts/e2e/agent-online.sh --web` for the browser checks against the real stack. The end-to-end workflow runs the web journeys too.

## The journeys

`e2e/journey.spec.ts` runs against the real local stack, with a real agent running sessions on its development runner. The script (`scripts/e2e/agent-online.sh`) creates `E2E_WEB_USER` and grants it ₹500; the journeys share one host, so they run one after another:
1. Home follows a session booked through the API to its charge.
2. On a laptop, the whole booking: `echo-input` with a greeting, a generated 12 MiB file uploaded in parts, the quote's numbers on the review, the session live (pulse, logs, checkpoints) to settled, the charge as the API has it, and `result.json` carrying the file's SHA-256. Its numbers go to `E2E_JOURNEY_REPORT`.
3. Run again fills the form from that session, with the same upload.
4. Not enough credit: the review gives both numbers and the button stays disabled.
5. Cancelling an upload deletes it.
6. The event stream drops (through a proxy the test cuts): the stale notice appears, polling keeps the figures moving, and the stream comes back.
7. On a phone, a running `long-run` session is stopped, shows its charge, and Run again works.

The admin journeys are `e2e/admin-journey.spec.ts` (the `admin-journey` project), run by `scripts/e2e/agent-online.sh` last: it makes a new person an admin with `grant-admin`, leaves one more host enrolled but not activated, and books a long run. In one page, because the admin session lives only in its memory, the journey sets up a second factor from the secret on the page and reaches the dashboard, activates the pending host, grants ₹1.25 and finds it in the audit log, and force-stops the run; the script then checks each action's one audit row in the database and the run's settlement.

The owner's journeys are `e2e/hosting-journey.spec.ts` (the `hosting-journey` project), run by `scripts/e2e/agent-online.sh` once every other scenario is over, so the machine they add changes nothing for them. They enrol a real agent with a fake RTX 4060 Laptop from the code on the page (`E2E_AGENT`, `E2E_AGENT_CA`, `E2E_GRPC_PORT`), and call `scripts/e2e/activate-host.sh` for the step an operator does by hand:
1. Add a machine from its name to connected, set its price, and have it activated.
2. Pause it and resume it; one host fewer fits a quote while it's paused.
3. Change its price; the quote's top price moves with it.
4. Earn from a session; the host site's home, Earnings and Sessions it ran agree, and equal the ledger.
5. Remove it; its agent is signed out and its earnings stay.

`scripts/e2e/agent-online.sh` (and `--web`) runs them. By hand against `--keep-running`: enrol and activate an agent and grant a user credit as the script's steps 4 to 7 do (docs/runbooks/local-stack.md), then `E2E_WEB_USER=<user> pnpm exec playwright test --project=journey`, with a fresh user each run.

## Browser tests

A browser test finds what it presses and checks by something that stays put when the words change in a review or a translation:

- a role and a test id (`data-testid`, named after what the control does: `stop`, `confirm`, `show-more`);
- a field's `name`;
- an address (`linkTo(scope, href)` in `e2e/support.ts`);
- a section by its heading's id (`region(scope, "history-title")`);
- or a state the screen carries (`data-state`, `data-step`, `data-phase`).

It never finds things by the words on the screen. Words are checked only where they are the point, such as money, a person's or a machine's name, or what a status or an error says, and each is wrapped in `words()` so a reader sees it's meant.

In the console:

- a table is `adminTable(page, name)`, by its `data-table` (the Table's `list` or `name`);
- a button's test id is its label's (`suspend`, `grant-credit`);
- in an `ActionSheet`, the submit is `confirm`, the cancel is `keep` and the reason is `[name="reason"]`, and `typeToConfirm` types the count.

`idleo/no-copy-locators` (`eslint-rules/no-copy-locators.js`) fails lint on a locator that finds by the product's words, anywhere in `e2e/`.

## The budgets

Measured on Lighthouse's mobile profile (a mid-range phone on 4G), and failed in CI when broken. Never loosen one without the product owner's say. If one truly can't be met, stop and report it with numbers.

| Budget | Limit | Where it's checked |
| --- | --- | --- |
| Largest contentful paint | at most 2.0 s | `lighthouserc.json` |
| Interaction to next paint | at most 200 ms | `e2e/lighthouse.spec.ts` (web-vitals, CPU slowed 4×: Home's menu and moving between screens, typing in the booking form, the session screen while its log streams) |
| Layout shift | 0 | `lighthouserc.json`, and every screen in `e2e/layout-shift.spec.ts` |
| Total blocking time | at most 150 ms | `lighthouserc.json` |
| First-load JavaScript, signed-in home | at most 150 KB gzipped on the renter app; 151.5 KB on the host site (raised from 150 KB on Dec 10, 2026, with the product owner's approval, for phone sign-in only: Firebase's phone code shares a module with the rest of its sign-in, and the host's first load was 150.8 KB with it; ADR 0068); and 190 KB on the admin site (its console frame and control room, 186.3 KB on Nov 11: the product owner's say, ADR 0058); none of another site's code | `scripts/first-load.ts` (once per site, `firstLoadKb` in `src/sites/sites.ts`), on the production build, sign-in adapter included; `scripts/site-modules.ts` for the whole of each build |
| The main script before a screen paints | `MAIN_SCRIPT_BUDGET_KB` with Brotli on each site: its size on Nov 3 plus 1 KB, the headroom before Session and Credit go up a round (ADR 0049) | `scripts/first-load.ts`, on the production build, naming the imports that grew it (`main-script-modules.json`, the host site's `main-script-modules.host.json`, the admin site's `main-script-modules.admin.json`) |
| Accessibility | Lighthouse 100, zero axe violations | `lighthouserc.json`, and every screen and state in `e2e/*screens.spec.ts` |
| A 10 MiB log | at most 2,000 lines in the page, every interaction within the app's 200 ms on a CPU slowed 4× | `e2e/performance.spec.ts` |

The 10 MiB log test held its interactions to 100 ms until Oct 9, stricter than the app's own budget; it's now held to the app's 200 ms (the product owner's yes), and still to 2,000 lines in the page.

Lighthouse measures sign-in, Home, Book (at the fine-tune's screen, where the questions are) and the session screen (a long run, live) three times each on the mobile profile, each from a cold cache, after one warm-up run that is neither kept nor counted (a screen's first load after the browser was on another one reads slow, and on CI's slower runner two such runs in three put Hosting at 2,026 ms), and `lhci` asserts the median of the three: one run alone carries the machine's noise. The budget and the median are what they were. The desktop profile runs once per screen, for the record. It also records, without asserting, a session the app has never listed opened by a link (`session-link`): its heading needs an API call on a new connection with a CORS preflight (ADR 0020). Every run's report, JSON and HTML, is in `.lighthouseci/` (`reports/` for the HTML) and `.lighthouseci-desktop/`, and CI keeps them as the `lighthouse` artifact of every run, passed or failed.

### Measuring Lighthouse

Every full Lighthouse run (`pnpm lighthouse`, the browser suite) also records Chrome's own throttling on each asserted mobile screen, the median of three runs, next to the simulated figure: report-only (the budget is the simulated 2.0 s), but it must stay under 2.5 s, so a drift shows before it is a problem. Those reports are in `.lighthouseci-devtools/`, not `.lighthouseci/`, which `lhci assert` holds to the budget. `pnpm lighthouse` runs `lhci assert` whether or not the browser run passed, and exits non-zero if either failed.

On CI (`LIGHTHOUSE_BASELINE` set to the file the last green run on main kept) the 2.5 s is reported but doesn't fail: the hosted runner reads about 0.4 s slower than a Mac. A screen fails there if it is more than 10% slower than that run's median, for Chrome's own throttling and for Credit with no kept figures. Every run writes its medians to `.lighthouseci-devtools/baseline.json`; main's green runs keep it as the `lighthouse-baseline` artifact. ADR 0018.

Credit is measured like every other screen, with the figures an earlier visit kept (src/api/persisted-cache.ts). Beside that, three runs with none kept are report-only, with the same 2.5 s ceiling, in `.lighthouseci-first-visit/`. With nothing kept, its largest paint, the available credit, waits for `/v1/wallet`, which can't be asked for before the app's own script has run, and Credit's own page load costs one more file than Home (ADR 0039, "The Credit page's speed"). That puts it at about 2.4 s.

Lighthouse's default, `throttlingMethod: "simulate"`, loads the page unthrottled and works out what a slow phone would have seen. `devtools` loads it through Chrome's own throttling (a 150 ms round trip, 1.6 Mbit/s, the CPU slowed 4×), so the numbers are what the browser really painted. `E2E_LIGHTHOUSE_MEASURE=simulate|devtools scripts/e2e/agent-online.sh --web` measures instead of asserting: only Lighthouse runs, five times on each of Home, Hosting, Add a machine, Link, Book and the live session (`E2E_LIGHTHOUSE_PAGES`, `E2E_LIGHTHOUSE_RUNS` change that), and every run's LCP is in `measure-<method>.json`. Whatever Lighthouse ran, its log and every report are kept in `private/logs/lighthouse-<date-time>/` (`mobile/`, `desktop/`, `web-lighthouse.log`), whether the budgets held or not.

What the two say, on the same build and stack (Oct 20, five runs each, mobile, LCP in ms):

| Screen | simulate: runs | median | devtools: runs | median |
| --- | --- | --- | --- | --- |
| Home | 2258 1956 1951 1805 1951 | 1951 | 2834 2147 2128 2128 2125 | 2128 |
| Book | 1951 1954 1952 1953 1953 | 1953 | 2161 2147 2154 2144 2239 | 2154 |
| Hosting | 2261 1955 1955 1955 1955 | 1955 | 2792 2150 2154 2143 2149 | 2150 |
| Add a machine | 1952 1802 1954 1955 1952 | 1952 | 2140 2150 2143 2172 2141 | 2143 |
| Link | 1955 1951 1957 1952 1951 | 1952 | 2283 2166 2147 2168 2154 | 2166 |
| Session | 2406 2101 2101 2101 2101 | 2101 (a file too many, see below) | 2798 2187 2183 2173 2180 | 2183 |

The session screen's 2101 was a regression of this round's own, found by this measurement: showing every input's size had made the session route load `useQueries` (react-query's hook, used only by Book's draft) as a file of its own, one more round trip on a slow connection. One `useQuery` over all of a session's uploads (`features/session/useInputFacts.ts`) puts it back at 1951 to 1952 on all five runs. A new hook or helper on a route is a file to check for (`ls dist/assets` and which chunks the route preloads), whatever it does.

Both are steady apart from a first, slower run on a page (a cold browser); the median of three, as `lhci` asserts, hides it. Real throttling puts every screen at about 2.15 s, 150 to 200 ms above what the simulation says and above the 2.0 s budget. Which of the two is the real phone isn't settled by this table: the budget was set, and the screens tuned, against the simulation (a 1.95 s plateau), so `simulate` stays the method the budget is held to, and the devtools numbers are the open question in the report.

The wait for the largest paint (`afterPaint`'s `largestPaintSettled`, used by Add a machine and the link approval, to keep their one request off the way to the page's largest paint) is gone: on the same build, five runs each, LCP with it was 1951 1955 1952 1959 1954 (Add a machine, median 1954) and 1803 1803 1952 1956 1954 (Link, 1952); without it 1954 1806 1955 1956 1952 (1954) and 1955 1957 1952 1956 1802 (1955). The same, so real people no longer wait for it (about 150 ms of settling after the largest paint, up to a second).

- each page's first frame is pre-rendered and adopted, not redrawn;
- each page loads one main script and one file of its own screen's (ADR 0049): the frame's shared modules and React come in that one script (`vite.config.ts`), and a second file beside a screen's own costs a whole round on a slow connection. The main script asks first, so it gets the page's open connection, and the style sheet is in the page;
- a screen with figures kept from an earlier visit paints them without the sign-in adapter, which loads after that paint (`src/main.tsx`, `RequireAuth`), so no page preloads it;
- the screen a page opens on is loaded before the first render, so React's Suspense never holds its paint back;
- anything later screens need loads two seconds in, or on hover or tap; the stop dialog's code only when it's needed;
- requests a screen doesn't need for its main content (Book's form and price hints, a session's stream and logs and their code, the header's credit, the refresh of restored figures) start after that content has painted, which means after its text is drawn in the app's font and the browser has reported the page's first contentful paint as presented (`afterPaint`, `useAfterPaint`): two frames alone can come before the text, or before a slow machine has put the frame on screen, and a request started then counts against the paint (Book went from 2.41 s to 1.95 s; on CI, a run whose form code started two frames after its paint but before it was presented took 2.14 s, against 1.89 s for one that waited);
- Book draws who could look at the job, its largest text on a phone, as soon as the address says what's wanted (a service or a template), before the GPU has answered, and the frame it holds until the form's code arrives already has the title and the template choice;
- react-query's mutation code is in the shell, as is the tick icon, rather than files of their own that Book and the session screen would each wait on (the session screen went from 2.10 s to 1.95 s); the words for problems aren't anywhere in a first load, and the API client waits for them before it hands on a refused request;
- skeletons are exactly the height of what replaces them;
- a font swapping in moves nothing: each face has an Arial fallback scaled to its metrics (web/DESIGN.md "Typography"), and the app preloads only Inter and the titles' face. The wordmark is drawn, not set.

## Looking at the screens by hand

The pictures aren't compared this round (the product owner, Oct 8): look at the screens yourself, in light and dark, at a phone's width and a laptop's.
- **Every screen and state, from invented data:** the UI review (below).
- **The real thing:** sign in at http://localhost:3000 as a user with credit, with an agent online (docs/runbooks/local-stack.md), and use the browser's device toolbar at 390 px and a window of 1280 px. The theme is in the account menu. How to reach each state:
  - **Finding and found:** they last well under a second on the local stack; `/session/?id=…` of a session the fixtures hold shows them, as above.
  - **Running:** request "Long run, 10 minutes" from Book.
  - **Done:** request "Fine-tune a model" with any folder as the model ("Choose folder") and any file as the data, or stop a long run. Both stay in My files (the account menu) for Run again.
  - **A resumed upload:** choose a large file, reload while it's going, and choose the same file again: it carries on from its last part.
  - **No GPU free:** Book's "Needs a big GPU" (24 GB): the card says "No GPU is free right now" and the button waits.
  - **Failed:** stop the agent (Ctrl-C) while a long run is going; the session moves on, then fails once no other host is free.
  - **Low credit:** a user whose credit covers only a few minutes (grant a small amount), on a long run.
  - **Stale:** stop the control plane while a session screen is open: "Live updates stopped", then "Couldn't refresh".

## Screenshots

Comparing pictures is off for now (`VISUAL_COMPARE=1` turns it back on). When it's on, every screen and state is compared with a baseline picture in light and dark, at 390 and 1280 px. The baselines are a CI artifact (`visual-baseline`), not files in git, and they're compared on every run:
- a picture that differs by more than 0.2% of its pixels fails;
- a new screen's picture is added automatically.

**To accept an intended change:**
1. Run the **web** workflow by hand (Actions → web → Run workflow) with **update screenshots** ticked.
2. Look at the new pictures in that run's `visual-baseline` artifact.
3. Merge. Later runs compare against them.

Locally, pictures are rendered differently from CI's Linux, so compare against your own: `VISUAL_BASELINE_DIR=visual-baseline pnpm e2e -- --update-snapshots=missing` once, then `pnpm e2e`. Or skip comparing with `SKIP_VISUAL=1`.

## The UI review

`pnpm ui-review` (web/e2e/ui-review.ts) pictures every screen of every site, the renter app, the host site, the admin site and the website, at 1440, 1280, 1024, 768 and 390 px in both themes, into `../private/ui-review/<date>/`: one `index.html` per site, grouped by screen, with filters for the theme, the width and the state, and one overall page with each site's counts. Each picture is checked as it's taken (e2e/ui-audit.ts: sideways scrolling, text cut off or truncated without its whole value, sizes off the type scale, spacing off the grid, numbers not right-aligned in tabular figures, money not grouped the Indian way, raw times, codes or ids in the text, title case, buttons that say "Submit", disabled controls that don't say why, a blank screen, a spinner standing in for content, the page's one h1 and its tab title, small touch targets on a phone, layout shift, and axe on each full state), and what it found is listed under the screen. It gates nothing: the specs do. The findings a person writes from it are `../private/ui-review/findings.md`.

Two sources of pictures:
- **the sweep** (e2e/ui-review.spec.ts): every page of every site (the sites' screen lists, the console's records, the website's built pages) in six states of its data, made from the sites' fixtures (e2e/fixtures-sites.ts, the console's `routes()`) in one place: `full`; `loading` (every request but the frame's held); `error` (every request but the frame's answered 503, once the retries are spent); `empty` (every list emptied); `long` (every name, title and description made long, with a long unbroken word, every email long); and `many` (every list 60 long);
- **the screens specs** (`*-screens.spec.ts`): every state they draw (a sheet open, a menu, a form's error), each `capture()` pictured and checked instead of failing, at the same widths.

To run it: the development sign-in server (`docker compose -p idleo-review -f ../control-plane/compose.yaml up -d sign-in`), and the four sites built against the fixtures' API: `node e2e/sweep/build.ts`. It serves each site that isn't answering from its build. All of it takes about four hours on a laptop; `--widths 1440,390 --themes dark --states full,error --no-specs` narrows it, `--grep` picks pages, `--index-only` lays out the pictures again, and `--before <an earlier run's folder>` adds a before-and-after page per site, the two side by side. On GitHub: Actions → ui-review → Run workflow (with an earlier run's id to compare), one job per width and theme; the `ui-review` artifact holds the pages.

## The sweep

`e2e/sweep/` presses everything, every night (`.github/workflows/sweep.yml`), and fails on anything it finds, so nothing that's fixed comes back. It takes no pictures: it reports text (`report.txt`), each problem once, with the pages it shows on.

- **Every page** of the four sites, from their own screen lists (`e2e/places.ts`, the UI review's too), so a new screen is in it without being added.
- **In every state it can be in** (`states.ts`): the UI review's six, and a first sign-in, an account with no invite code yet, one on hold, one in a country that isn't open, currencies with two, no and three decimals, a sign-in that ran out, a slow API and no connection.
- **Looked at** at 1440, 1280, 768 and 390 px: nothing past the side, cut off or drawn over other text; nothing blank; no code, raw time or title case in the words; axe.
- **Pressed** (`press.ts`): every link followed and Back pressed; every button, menu item, tab and switch, which must do something; every field filled; every dialog opened, pressed through, and closed with Esc, which gives focus back; every form sent empty, with nonsense, and filled in. A disabled control must say why.
- **Against the API's contract** (`contract.ts`): `api/openapi.yaml` answers every write with a body its schema allows, and checks what the screen sent. A form that sends what the API would only refuse is a problem, and so is any console error or failed request.
- **In two pseudo-languages** (`--pseudo`, `scripts/pseudo-words.ts`), accented and 40% longer, one of them right to left: plain English left on the page is a sentence that can't be translated, and a layout that breaks would break in German or Arabic.
- **The marketing pages** in Chrome, Safari, Firefox and an iPhone (`landing.spec.ts`). The live planet needs a real GPU: `SWEEP_GPU=1 node e2e/sweep/run.ts --project "sweep-landing-*"` on a Mac also scrolls the page under the live planet at a quarter of the CPU's speed, resizes it and takes its GPU away.

- **The Windows app's two windows** (`windows.spec.ts`, ADR 0061): setup, every step and failure, and the IdleO window, each tab in each state, in both themes, from the browser preview (`cargo run -p setup --example preview`, from `agent/`).

`--grep "host /laptop"`, `--states full,empty`, `--project sweep-phone` and `--look-only` narrow it. It needs the development sign-in server, as the UI review does, and no stack.

A problem it finds is fixed where it comes from, in the shared piece, never by leaving it out of the sweep.

## The component gallery

Each development server (`pnpm dev`, `pnpm dev:host`, `pnpm dev:admin`) serves `/_gallery`: the tokens, then every shared component in each variant and state (the buttons pending and disabled, the form fields with help and errors, the tiles, the loading, empty, error and stale states, the state chips, the console's own set), in the theme chosen at its top, or both side by side (`/_gallery?both`). It's where a pattern is checked and fixed once. It's a development server's alone (vite.config.ts, `galleryPage`, `apply: "serve"`): no build has it, and `scripts/site-modules.ts` fails a build that holds any of `src/gallery/`.


## Layout

| Path | What's there |
| --- | --- |
| `src/design/` | The tokens (the one place for colours, sizes and durations), the contrast check, the theme |
| `src/brand/` | The working name, the accent, the wordmark; `public/icon.svg` is the favicon |
| `src/auth/` | Sign-in: the adapters, and the one place the Firebase SDK is imported |
| `src/api/` | The typed client, the 401 retry, the queries and their cache rules, the home's kept figures, the event stream (`stream.ts`, `session-follower.ts`, `useLiveSession.ts`) and logs |
| `src/components/` | The shell (bars, menu) and the UI components |
| `src/features/` | The screens: `home`, `book` (the screen generator, the upload manager, the quote), `files` (My files), `session` (live: figures, logs, checkpoints), `sessions`, `credit`, `sign-in`, and `admin` (the console, its client with the admin session held in memory, the action sheet) |
| `src/lib/money.ts` | `formatMoney`, the only way money is shown |
| `e2e/` | Playwright: screens (`*screens.spec.ts`), layout shift, Firebase sign-in, the journeys, Lighthouse, the 10 MiB log, the gallery recordings; `fixtures.ts` is the one builder of invented data, and its figures add up (`src/test/fixtures.test.ts`) |
| `scripts/` | The theme generator, post-build (CSP, screens, pre-render), the server, the size check, the font subset, the gallery |

## The public site

The website (ADR 0029), at its own address (`IDLEO_SITE_URL`; the app has `IDLEO_APP_URL`): the landing page (`/`; `/about/` redirects to it), pricing, what each GPU runs, the host pitch with an earnings calculator, the docs, contact, and the legal pages of each market's set (`docs/site/legal/`; "Being drafted." until a lawyer's text is there). They are static HTML written at build time from `src/site/` into `dist-website/` by `pnpm build:site`, apart from the app's `dist/`, so nothing of the app can load on them and none of their pages are in the app. `pnpm serve:site` serves them on :3002; the app is `pnpm serve` on :3000.

- **Live figures** come from `GET /v1/public/availability`, asked after the page has painted by `src/site/islands/pricing.ts` and `earn.ts`. Every row they fill is already on the page at its final size, so nothing moves.
- **The visitor's currency** (ADR 0066): `availability.ts` asks for the prices in their country's currency, or the one they chose (kept in `localStorage`), and writes every figure on the page in the answer's. A figure in an example panel is `data-money`, in paise. `countries.ts` says which countries are open and takes an email address for the others.
- **The docs** are `../docs/site/*.md` plus three pages made from the code: services from `../templates/catalog.yaml`, the command line from `../docs/site/generated/cli.md` (the CLI keeps it current), and the API from `../api/openapi.yaml`.
- **Settings:** a staging or production build, of the app or the website, needs `IDLEO_SITE_URL` (the website's https address, for the sitemap and canonical links) and `IDLEO_APP_URL` (the app's, where "Log in", "Get started" and "Start hosting" lead, built by `entryLinks` in `src/site/paths.ts`); a local build has :3002 and :3000. A deployed build without either is refused.
- **Budgets for public pages** (Lighthouse's mobile profile, the median of 3): LCP 1.5 s, TBT 100 ms, CLS 0, accessibility 100, SEO 100, and a first load of 80 KB (`pnpm size`). `lighthouserc.json` holds them beside the app's; `e2e/public-lighthouse.spec.ts` measures them.
- **The home page's planet** (web/DESIGN.md "The website", ADR 0086) is a build of its own, `vite.motion.config.ts` from `src/motion/`: one small WebGL program with no library, and its still frame. `pnpm build:site` runs it, `scripts/build-site.ts` copies it under `/site-assets/motion/` and names its entry in the body's `data-motion`, and `src/site/islands/motion.ts` adds it once the page has loaded and the browser is idle. The page is whole without it. `pnpm size` counts every script the home page ever loads, the planet's included: 60 KB gzipped at most. The site bundle's own 60 KB (`scripts/site/bundle.test.ts`) doesn't count it.
- **Reading pages** (the docs, the legal pages, security, help) share `src/site/pages/Reading.tsx`: the sibling list, the text, and "On this page", which `src/site/islands/reading.ts` keeps in step with the scroll.
- **Tests:** `src/site/*.test.ts(x)` (the calculator, the pricing figures, the pages), `scripts/site/*.test.ts` (the docs generators, the bundle) and `e2e/public-screens.spec.ts` (axe, the pricing states, no layout shift, no app code).
