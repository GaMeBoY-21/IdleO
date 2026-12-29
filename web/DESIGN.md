# The IdleO design language

The standard every screen is checked against, now and later. Numbers, not adjectives: if a screen breaks a rule here, the screen is wrong, or this file changes first, with the product owner's say.

The look is **the IdleO system** (ADR 0060, which supersedes ADR 0043's Night Shift): Linear's structure (`design-reference/linear.md`) with IdleO's identity. A surface ladder, hairline borders instead of shadows, compact controls, quiet type with negative tracking on headings, and a single accent, volt, used sparingly. It is not Linear's name, its fonts or its lavender. It comes in two themes with one layout: dark, the default, and light, which follows the device. Renters pick the exact GPU they rent (ADR 0087).

The tokens below live in code in one place, `web/src/design/tokens.ts` (the brand's name and wordmark in `web/src/brand/brand.ts`, so the brand stays one change), and Tailwind's theme and the fonts are built from them (`web/scripts/tokens-css.ts`). Nothing outside that file names a colour, a size or a duration; a lint rule refuses raw colours and arbitrary values.

## Who it's for

- **Renters** are engineering students and small teams who want a GPU for an hour without learning a cloud console.
  - They book sessions and use their outputs on a **laptop**, because that's where their code, datasets and notebooks are.
  - They check a running session, stop it, or see what it cost from wherever they are, often a **phone**.
- **Hosts** are gaming-laptop owners who want to know one thing: "is my machine earning, and is it safe?" Their laptop is busy hosting, so they check in from their **phone**.

**So both sizes are first-class, each for its job:**
- the laptop is the main place for booking and for working with outputs;
- the phone must be excellent for checking status, stopping a session, seeing credit and cost, and a host's online status and earnings.

Each screen is designed first for the size it's mostly used on, then checked fully at the other. No screen may be broken or cramped at 360 px or at 1280 px.

| Screen | Designed first for | Must also be complete on |
| --- | --- | --- |
| Sign-in, welcome | Phone | Laptop |
| Home (what's running, credit, what to run) | Phone | Laptop |
| GPUs, comparing them, one GPU, renting it | Laptop | Phone |
| Session: starting, live, done | Phone | Laptop |
| All sessions | Phone | Laptop |
| Credit history | Phone | Laptop |
| Hosting: the tab, one machine, price and limits, sessions it ran, earnings | Phone | Laptop |
| Add a machine | Laptop | Phone |

## Principles

1. **One question per screen, one obvious next step.** A screen asks one thing in big type ("What do you want to run?") and has at most one primary button (volt with canvas text; `primary`): its next step. A screen that only shows information may have none. Two primary buttons on one screen is a bug. The one exception is a list of GPUs, where every free one has its own **Rent** in volt, and nothing else there is volt; on the page that rents one, "Rent this GPU" is its one primary.
2. **Renters pick their GPU** (ADR 0087, which replaces ADR 0021's ride). They see the GPUs that are online, compare them, choose one and rent it. They get exactly that one at the price they saw, or are told plainly that it's gone and shown others: never another in its place without a yes. A figure nobody measured or reported says so ("Not measured", "Not reported") and is never guessed, and nothing on a card says whose laptop it is.
3. **Money is always exact and always visible where it matters:** credit, the price before renting, the cost so far while a session runs, and the final charge.
   - Money is formatted from whole minor units in its own currency, grouped as the reader's language does (₹1,23,456.78 in India), never through floating point.
   - There is one formatting function in the whole app, `formatMoney` in `web/src/lib/money.ts`. It refuses anything that isn't a whole number of minor units, and writes the account's currency unless it's given another.
   - Money is always shown in tabular figures, so digits line up and don't jitter as they change.
4. **The app never lies about state.**
   - Live data looks live: a session that's running shows when it was last refreshed.
   - Stale data says so: if a refresh fails, the old figures stay with a line saying when they're from and that the app is retrying.
   - Nothing pretends to have succeeded before the server agrees. No optimistic money updates, ever: a charge, a hold or a stop appears only once the API has returned it.
5. **Calm, fast and quiet.**
   - No spinner where a skeleton fits. A spinner is allowed only inside a button that has been pressed, for at most the length of that request.
   - No modal where a page works. The dialogs are the one that confirms stopping a session and, since Oct 13 (ADR 0028), the sheet that takes a report of a problem: a choice of six reasons and what happened, which the product owner asked to be a short sheet, not a page. What can wait (a service's advanced settings) is one row that opens in place, with its defaults set; deleting from My files asks once more in its own row.
   - No jargon. Say "GPU memory", not "VRAM", unless it's next to a number ("24 GB GPU memory").
   - Error messages say what happened and what to do next, in that order: "That code has expired. Send a new one."
6. **Speed is a feature.** Navigation feels instant. Every interaction shows a response within 100 ms, even if that's only a pressed state. Data a screen has already seen is shown at once from the cache, then refreshed.


## Typography

- **Two families, both self-hosted** (SIL Open Font License 1.1; each licence is in `web/public/fonts/` beside its file). No request ever goes to a font service. Each is a subset cut by `web/scripts/subset-font.sh`: Basic Latin, Latin-1, the punctuation we use, the arrows, the minus sign, `≈` (U+2248) and the rupee sign (₹, U+20B9); tabular figures kept.
  - **Inter** for everything, one variable file for weights 400 to 700.
  - **JetBrains Mono**, weight 400, for ids, logs and code (`font-mono`), and nothing else.
  - Archivo is gone: there is no uppercase headline face and no uppercase headline.
- **Files** (WOFF2): `inter-400-700.woff2` 16.8 KB, `inter-400-700-latin1.woff2` 9.2 KB (Inter's accented letters, fetched only by a page that has one) and `jetbrains-mono-400.woff2` 18.3 KB. Both the app and the website preload Inter alone (16.8 KB); the wordmark is drawn, so it needs no file (ADR 0049). The website's code is set in the reader's own monospace font, so JetBrains Mono is the app's alone. The first-screen files hold Basic Latin and the few signs we use (a test keeps every other accented letter out of our own text).
- **They swap.** Each face is `font-display: swap`, over a fallback of Arial (or Liberation Sans or Arimo, which have its metrics, on a machine without Arial: Linux, ChromeOS, the build's browser) scaled to the face's metrics (`size-adjust`, `ascent-override`, `descent-override`; generated from the same table), so the swap moves nothing: cumulative layout shift stays 0.
- **Numbers** (money, durations, counts, times) use tabular figures everywhere: the body sets `font-variant-numeric: tabular-nums`, and the `tabular` class sets it where a component resets it.
- **Weights:** 400 for reading, 500 for buttons, navigation, labels and card titles, 600 for page and section titles, heroes and figures. Nothing is heavier than 600. Headings are tight: negative letter-spacing is built into the token of every size from `section` up (−0.2 px at 18, −0.4 px at 24, −0.6 px at 28, −1.0 px at 40, −1.8 px at 56 and the timers).
- **The eyebrow** is `text-eyebrow`: 12 px at 500, tracked +0.4 px, in sentence case.
- **One hierarchy, on every screen:** page title 22/600 in the apps and the console (`text-title`, `.laptop-dense` and the console's `.dense`; 28 on the website); section 18/600 (`text-section`); body 14–15 (`text-button`, `text-body`); a label 13/500 in `ink-subtle` (`TileLabel`); meta 12–13 in `ink-subtle`; numbers in tabular figures. **Meta is never louder than what it describes:** a card's name comes first, what you bring under it in `ink-muted`, its typical time and cost last in `ink-subtle`.
- **One colour for each role:** content in `ink`, descriptions in `ink-muted`, labels and meta in `ink-subtle`. Nothing is squeezed into a column that breaks it a word a line, and no email or name is cut short without its whole value on hover and focus: it wraps instead.

| Token | Size / line height | Used for |
| --- | --- | --- |
| `text-caption` | 12 / 18 px | Captions, timestamps, chips, the line under a field |
| `text-small` | 13 / 20 px | Secondary text, table cells, help lines |
| `text-button` | 14 / 20 px | Buttons, navigation (weight 500) |
| `text-body` | 15 / 24 px | Reading text (14 px in the console, set once by `.dense`) |
| `text-card` | 16 / 24 px | A card's or an option's title (weight 500) |
| `text-lede` | 18 / 28 px | The website's opening paragraph (regular) |
| `text-section` | 18 / 26 px | A section's title (weight 600, −0.2 px) |
| `text-figure` | 24 / 28 px | A figure on a small card (weight 600) |
| `text-title` | 28 / 34 px | A page's title (weight 600, −0.6 px); 22 / 28 px in the apps |
| `text-hero` | 40 / 44 px | A page hero, a big figure (weight 600, −1.0 px) |
| `text-display` | 56 / 62 px | The website's headline (weight 600, −1.8 px) |
| `text-timer` | 54 / 54 px | The running timer on a phone, and the big credit |
| `text-timer-lg` | 60 / 60 px | The running timer in the live session's band |
| `text-timer-xl` | 72 / 72 px | The running timer on a laptop |

## Colour

Two themes with the same layout. The **dark** theme is the default: a near-black canvas (`#08090A`) and a ladder of four surfaces, each a step lighter. The **light** theme is a white canvas and the same ladder going the other way. Both have hairline borders and no shadows.

- **Choosing.** An Appearance choice (Match my device, Light, Dark) is a cookie on the parent domain, so the website and the app, on different addresses of one domain, share it on the same browser; it is never a server setting. In the app it is under Account, and on the website a small switch in the footer. With no choice, both follow the device's setting (`prefers-color-scheme`); with no setting, dark.
- **No flash.** A tiny inline script in each page's head (`themeBootScript`, allowed by its hash in the content security policy) reads the cookie and sets `data-theme` on `<html>` before the first paint. Every colour token has a dark and a light value in `tokens.ts`, switched by that one attribute (and by the device's setting when there is none).
- **The surface ladder.** The page is `canvas`; a card is `surface-1` with a 1 px `hairline`; what is on a card, or hovered, or selected, is the next step up (`surface-2`, `surface-3`). Depth is the ladder and the hairlines, never a shadow. The only shadows are a soft one on what floats over a scrim (a menu, a popover, a dialog: `shadow-menu`), and a faint top-edge highlight on a lifted panel (`shadow-lift`).
- **Volt is the one accent** (`#C8FF3D`, with canvas text on it). It is used only for: the screen's one primary button, the focus ring (2 px, at half strength in the dark theme), the lit i's dot (the wordmark's letters are ink), and live or running indicators. It is never a background, a card fill, an icon's colour or decoration. A switch that's on is an `ink` fill with a `canvas` knob, never volt, so a page of settings stays calm. A hover shade (`volt-hover`) and a pressed shade (`volt-pressed`) exist. In the light theme, where volt fails contrast as text and as a ring, `live` and `focus` are a darker volt (`#4A7300`); the primary button is still volt with canvas text.
- **Status colours** (`success`, `warning`, `danger`, `info`) are muted and for chips' dots, small marks and charts. They are never fills, with one exception: the danger button is solid, in the confirm dialog only. A status chip is a `surface-2` pill with 12 px text, a coloured dot and words.
- **Colour is never the only signal.** A state chip has a word in it; an error has an icon and a sentence; the selected option has a check.
- **Two values are a hair off the reference** so the contrast table holds in both themes: the light theme's `ink-subtle` and `ink-tertiary` are darker than the reference's, and `control` (the border of a field or a switch, WCAG 1.4.11) is stronger than a hairline.

| Token | Dark | Light | Used for |
| --- | --- | --- | --- |
| `canvas` | `#08090A` | `#FFFFFF` | The page |
| `surface-1` | `#0F1011` | `#F7F8F8` | Cards, the sidebar, a field, a secondary button |
| `surface-2` | `#141516` | `#F1F2F3` | A card on a card, a hover, a chip's fill, a menu |
| `surface-3` | `#18191A` | `#EBECEE` | The current nav item, a selected option, a skeleton |
| `surface-4` | `#1C1D1F` | `#E4E5E7` | A skeleton's shimmer, a pressed fill |
| `hairline` | `#23252A` | `#E4E5E7` | A card's border, dividers between rows |
| `hairline-strong` | `#34343A` | `#D6D8DB` | A secondary button's border, a dialog's edge |
| `hairline-tertiary` | `#3E3E44` | `#C9CBCF` | A selected option's border, a quiet bar |
| `control` | `#666B73` | `#80858E` | A field's, switch's and radio's outline (must meet 3:1) |
| `ink` | `#F7F8F8` | `#0B0C0E` | Primary text and headings |
| `ink-muted` | `#D0D6E0` | `#3C4149` | Emphasised body text |
| `ink-subtle` | `#8A8F98` | `#5F646D` | Secondary text, captions, table heads |
| `ink-tertiary` | `#80858E` | `#666B74` | Placeholders, quiet labels |
| `volt` | `#C8FF3D` | `#C8FF3D` | The screen's one primary button |
| `volt-hover` | `#D6FF6E` | `#D6FF6E` | The primary button when hovered |
| `volt-pressed` | `#B3E02F` | `#B3E02F` | The primary button when pressed |
| `on-volt` | `#08090A` | `#08090A` | Text on volt |
| `live` | `#C8FF3D` | `#4A7300` | Live and running marks, progress, the brand mark |
| `focus` | `#688423` | `#4A7300` | The 2 px focus ring, offset 2 px |
| `success` | `#27A644` | `#1F8A3C` | A done or healthy dot, a chart's good series |
| `warning` | `#D9A400` | `#A07400` | A warning's icon and dot |
| `danger` | `#EB5A5F` | `#C0262D` | Errors, a failed dot, the danger button's text |
| `info` | `#4C8DF6` | `#2F6FE0` | An information icon and dot |
| `danger-fg` | `#08090A` | `#FFFFFF` | Text on a solid danger button (the confirm dialog) |
| `scrim` | `#000000` | `#000000` | The dimmed page behind a dialog (at 60%) |
| `paper` | `#FFFFFF` | `#FFFFFF` | A QR code's ground: always white |

### Contrast, WCAG 2.2 AA

Every text pair meets 4.5:1 (1.4.3; the 24 px and larger headlines need only 3:1 and are held to 4.5:1 too), and every control outline, focus ring and graphic meets 3:1 (1.4.11). `web/src/design/tokens.test.ts` computes each ratio from the tokens, **in both themes**, and fails if any is below its minimum, or if it differs from this table by more than 0.01. Tertiary text is for placeholders and quiet labels on the canvas and the first two surfaces only; it never sits on a hover fill.

| Foreground on background | Dark | Light | Minimum |
| --- | --- | --- | --- |
| `ink` on `canvas` | 18.73 | 19.57 | 4.5 |
| `ink` on `surface-1` | 17.90 | 18.39 | 4.5 |
| `ink` on `surface-2` | 17.18 | 17.46 | 4.5 |
| `ink` on `surface-3` | 16.55 | 16.55 | 4.5 |
| `ink` on `surface-4` | 15.85 | 15.52 | 4.5 |
| `ink-muted` on `canvas` | 13.64 | 10.27 | 4.5 |
| `ink-muted` on `surface-1` | 13.04 | 9.65 | 4.5 |
| `ink-muted` on `surface-2` | 12.52 | 9.16 | 4.5 |
| `ink-muted` on `surface-3` | 12.05 | 8.69 | 4.5 |
| `ink-subtle` on `canvas` | 6.13 | 5.95 | 4.5 |
| `ink-subtle` on `surface-1` | 5.86 | 5.59 | 4.5 |
| `ink-subtle` on `surface-2` | 5.63 | 5.31 | 4.5 |
| `ink-subtle` on `surface-3` | 5.42 | 5.03 | 4.5 |
| `ink-tertiary` on `canvas` | 5.37 | 5.36 | 4.5 |
| `ink-tertiary` on `surface-1` | 5.14 | 5.03 | 4.5 |
| `ink-tertiary` on `surface-2` | 4.93 | 4.78 | 4.5 |
| `on-volt` on `volt` | 16.92 | 16.92 | 4.5 |
| `on-volt` on `volt-hover` | 17.45 | 17.45 | 4.5 |
| `on-volt` on `volt-pressed` | 12.92 | 12.92 | 4.5 |
| `live` on `canvas` | 16.92 | 5.61 | 4.5 |
| `live` on `surface-1` | 16.17 | 5.27 | 4.5 |
| `live` on `surface-2` | 15.52 | 5.00 | 4.5 |
| `danger` on `canvas` | 5.85 | 5.90 | 4.5 |
| `danger` on `surface-1` | 5.59 | 5.55 | 4.5 |
| `danger` on `surface-2` | 5.36 | 5.27 | 4.5 |
| `danger` on `surface-3` | 5.16 | 5.00 | 4.5 |
| `danger` on `surface-4` | 4.95 | 4.68 | 4.5 |
| `danger-fg` on `danger` | 5.85 | 5.90 | 4.5 |
| `control` on `canvas` | 3.72 | 3.71 | 3 |
| `control` on `surface-1` | 3.55 | 3.49 | 3 |
| `control` on `surface-2` | 3.41 | 3.31 | 3 |
| `focus` on `canvas` | 4.66 | 5.61 | 3 |
| `focus` on `surface-1` | 4.46 | 5.27 | 3 |
| `focus` on `surface-2` | 4.28 | 5.00 | 3 |
| `focus` on `surface-3` | 4.12 | 4.75 | 3 |
| `success` on `canvas` | 6.29 | 4.41 | 3 |
| `success` on `surface-1` | 6.01 | 4.15 | 3 |
| `success` on `surface-2` | 5.77 | 3.94 | 3 |
| `warning` on `canvas` | 8.79 | 4.21 | 3 |
| `warning` on `surface-1` | 8.40 | 3.95 | 3 |
| `warning` on `surface-2` | 8.06 | 3.75 | 3 |
| `info` on `canvas` | 6.12 | 4.70 | 3 |
| `info` on `surface-1` | 5.85 | 4.41 | 3 |
| `info` on `surface-2` | 5.61 | 4.19 | 3 |
| `live` on `hairline` | 13.02 | 4.45 | 3 |

## Shapes and space

- **Cards, depth from the ladder.** A card is `surface-1` with a 1 px `hairline` and 12 px corners (`rounded-card`), 16 to 20 px of padding. A raised card (`surface-2`) is what matters now. A big panel (`rounded-panel`, 16 px: a dialog, a sheet, the website's framed pictures) also gets the faint top-edge highlight. There are no shadows beside the menu's and the lifted panel's.
- **Corners:** 6 px on tags (`rounded-tag`); 8 px on buttons and inputs (`rounded-control`); 12 px on cards (`rounded-card`); 16 px on big panels (`rounded-panel`); pills (`rounded-full`) on status chips, segmented tabs and the avatar.
- **The selected option** goes up the ladder (`surface-3`) with a stronger border and a check; the ones not selected are plain cards.
- **Spacing is a 4 px base:** 4, 8, 12, 16, 24, 32, 48, 96 px. Padding, margins and gaps stay on the 4/8 px grid and a lint rule (`idleo/design-tokens`) refuses the off-grid half steps (2, 6, 10, 12, 14, 18, 20 px and the rest) there; they stay only for heights and line heights. A button's side padding is 16 px (`px-button`). Larger steps for widths, heights and skeletons are the scale's own: 128 to 384 px.
  - Between sections: 24 to 32 px in the app, 96 px on the website; between a card's title and its content: 16 px; between options: 8 px.
- **Heights:** buttons and inputs 32 px (`min-h-control`); 40 px for the large button at the foot of a flow; the top bar 48 px; table rows 36 to 40 px. On a touch screen (`pointer-coarse`) every control is 44 px (`touch`), so a thumb always has its target, WCAG 2.5.8; what is drawn smaller (a text link on its own, a sort button) has the rest of its 44 px unseen around it (`src/design/touch.css`).
- **Named sizes:** the log panel at least 384 px (`panel`); the website's framed pictures use the same components as the app.
- **The layout:**

| Width | Layout | Margin |
| --- | --- | --- |
| Up to 767 px (phone) | One column of cards; a 48 px header and a docked 56 px bottom tab bar of the five most used destinations and "More"; renting a GPU and the session are full-screen flows with a back button | 16 px |
| 768 px and up (tablet, small laptop) | The left sidebar and the 48 px top bar; the same cards, wider | 32 px |
| 1200 px and up (laptop) | The sidebar and a twelve-column grid, content at most 1440 px on the renter and host sites (1360 inside its padding), centred in the space beside the sidebar, the same on every page (full width in the console) | 40 px |

- **Navigation:** each site has its own (ADR 0058, `src/sites/<site>/site.ts`). The renter app: Home, GPUs, Sessions, My files and Credit. The host site: Home, Laptops, Earnings, Payouts and Help. Neither has the other's screens; the account menu has one quiet link to the other ("Earn with your laptop", "Rent a GPU").
  - **Laptop and tablet:** a **left sidebar**, 240 px wide (collapsible to 56 px of icons, remembered per browser), on `surface-1` with a hairline on its right: the lit-i wordmark and the collapse button at the top, then the site's destinations (32 px rows, each with its Lucide icon at 16 px), and at the foot the account: its avatar and name, opening a menu of Account, Appearance (Match my device, Light, Dark), the other site and Sign out. The current item goes up to `surface-3` with ink text and a 2 px ink bar at its edge; every row has a 150 ms hover. A local build says so in one quiet line above the account (the development runner's note); no other build has it. A **top bar** of 48 px runs over the content: breadcrumbs on the left; on the right the site's figure (the renter's credit), the command palette with its hint (⌘K or Ctrl K: every page of the site, by name) and the bell.
  - **Phone (under 768 px):** the sidebar becomes a **bottom tab bar** on `surface-1`, 56 px tall and docked to the edge with a hairline over it: the site's five destinations and "More", which opens the account, the other site and Sign out. The current one is in the ink colour, the others in `ink-subtle`. Renting a GPU and the session screen are flows: on a phone they are full screen with their own back button.
  - A laptop and its price and limits, adding one and approving a link are flows on the host site's phone layout, with their own back button; its home and its earnings keep the bar.
- **Switches** are 24 px tall (28 px on a touch screen), a whole target; on is ink, never volt.

## Buttons

8 px corners, 32 px tall (28 in the console's tables; 44 on a touch screen), 8 × 16 px of padding, Inter at 14 px and weight 500.

- **Primary** (`primary`): volt with canvas text, a hover and a pressed shade. At most one on a screen.
- **Secondary** (`secondary`): `surface-1` with a `hairline-strong` border, for the other choices.
- **Ghost** (`ghost`): no fill, a `surface-2` hover, for everyday and quiet actions.
- **Danger** (`danger`): a ghost button with danger text. It turns solid (`solid`) only in the confirm dialog.
- **Quiet:** a text action, like "Change".
- **Large** (`large`): 40 px, the one at the foot of a flow.
- **Chips and segmented tabs** are pills; the chosen one goes up the ladder. A pressed button that's waiting shows a small spinner inside it.
- **Disabled** is plainly off, whatever the variant: `surface-2` with `ink-tertiary` text, never a faded volt. One that can't be pressed says why on hover and on focus (`why`: it stays focusable, `aria-disabled`, and the reason is its description).
- **Never a red error where there's a fix:** the fix is the action. Short of credit, "Rent this GPU" becomes "Add ₹5.40 credit", which opens Credit and comes back to it as it was left. Red is for real failures.
- **Inputs** are `surface-1` with a `control` border and, on focus, the volt ring.

## Motion

- **One duration** (`motion` in tokens.ts; `duration-press`, `duration-appear`, `duration-large`): 150 ms ease-out on a hover, a press, a menu, a sheet, a toast. Nothing longer, but for the continuous motions below. A number of milliseconds in a component fails lint.
- **Layers** (`layers` in tokens.ts), by name, never a z-index number: `z-raised` (sticky rows and bars, the sidebar), `z-sticky` (a table's head over its pinned cells), `z-popover` (menus), `z-overlay` and `z-sheet` (a dialog's scrim and the dialog), `z-toast`, and `z-above` (a step-up over a sheet).
- **One easing curve**, ease-out: `cubic-bezier(0, 0, 0.2, 1)`.
- **What moves:** opacity and small translations (at most 8 px) of things appearing or leaving; colour on hover and press; the skeleton's shimmer.
- **A card that is a link goes up one step of the ladder on hover** (`tile-motion`). Nothing lifts or scales.
- **The one continuous motion** takes 2 seconds and stops under reduced motion:
  - **the running pulse:** while a session is `RUNNING`, the dot beside its state pulses its opacity;
  - No other decorative motion.
- **What never moves:** money figures (they change in place, never count up), page layout, and anything the person is reading or about to tap.
- **`prefers-reduced-motion: reduce` removes all non-essential motion:** no translations, no shimmer, no pulse. Changes are instant; only focus and state colours remain.
- **No layout shift, ever** (cumulative layout shift 0 on every screen):
  - skeletons have the same size as the content that replaces them;
  - images and icons have fixed dimensions;
  - a font swapping in moves nothing, because its fallback is scaled to its metrics (see Typography);
  - **banners push the content below them down; they never cover it** (the product owner, Oct 8): they're rare and important, and covering would hide what you're reading. A banner is about the service or the screen (messages paused, maintenance, low credit), never a notice: **a new notice stays behind the bell** (the product owner, Dec 26), which raises its count and says it once to a screen reader.

## States

Every view that shows data designs four states before it's built:

| State | What it shows |
| --- | --- |
| **Loading** | A skeleton with the shape of the content: same cards, same heights, no text. No spinner. |
| **Empty** | Why it's empty and what to do: "No sessions yet. Pick a GPU to run your first one." With the one next step as the primary action. |
| **Error** | What happened, in a sentence, plus a Retry button: "We couldn't load your sessions. Check your connection and try again." Never a raw status code. |
| **Partial or stale** | The data it has, plus one line at the top: "Couldn't refresh. Showing figures from 12:04. Retrying…" Stale money is never presented as current, and nothing says "Live" while it's stale. |

## Times

- **Relative where it's about how long ago:** "started 18 min ago", "2 h ago", "yesterday", then the date after a week. The exact time is in the `<time>` element's `datetime` and its title.
- **Elapsed time ticks** every second while a session runs, as a clock ("18:42", "1:02:05"), and stops when it ends. Durations of ended sessions keep seconds only under ten minutes ("6 min 10 s", "41 min").
- **One clock for the app** (`src/lib/clock.ts`): every relative time moves on together every 30 seconds, and every elapsed time every second, from a single timer.

## The six patterns

Every page is one of these, or two of them one after the other. Each is built once; a page that needs something they haven't got changes the pattern, never only itself. They're judged by looking at pictures at 1440 × 789, 1536 × 730, 1280 × 650 and 1920 × 950, and at 390, in both themes.

**Rules they share**
- Structure comes from alignment and space. A frame goes round one object, or round a strip of what belongs together with hairlines inside it (`.stack`, `.figures`), never round a page's section, and never a frame in a frame.
- A heading differs from what's under it in at least two of size, weight and colour, and is never the fainter of the two.
- Nothing is reserved that can be seen: an error takes its room as it appears, and what may not come is drawn only with its content. Layout shift is still zero.
- A list with nothing in it is one line and one action inside its own frame (`EmptyState`).
- The keyboard's focus has a ring; a click has none.
- Volt is the one main action of a page. An amount, a "Paid" or a "Verified" is ink.
- Nothing is added to fill a space: no invented words, figures or claims.

### Reading

The docs, the legal pages, help. See "The website".

### Settings

Every page of Account. The sidebar becomes Account's own (with a way back), so there's never navigation beside navigation. A page is sections under one another (`.settings-section`): the section's name and what it's about at the start, its rows beside it. A row (`.setting`) is its label, what it's set to, and its control at the end of the line, a hairline between two. Notifications are one table of a kind and its two switches, the locked ones with their reason. Signing out everywhere and deleting the account come last, each a danger button behind a confirm dialog.

### Forms

- A field is its label, its control and what's under it, 6 px apart; 16 px between two. Short fields share a row from 768 px (`.fields`), a field and its one button share a line (`.field-row`).
- One height for every field, select and button. A text box starts at five lines and grows with what's written.
- The button closes the form at its right end. What helps (an answer's time, earlier messages, what it comes to) sits beside the form, never in a column of tips.
- Tick boxes, switches, selects and sliders are ours, in both themes. A refused field is red, its ring too, with the reason under it.
- **Signed-out screens** (`SignInFrame`: sign-in, a code, a password, joining, the invite, a command line's approval) are one 400 px column down the middle, with no card, its top always the same distance down, so nothing jumps from step to step.

### Lists

One full-width table: its filters on one line over it, rows of 36 to 40 px, the row's own actions at its end and never louder than its name, numbers at the right. A short column is as wide as what's in it and the name has what's left; a column that matters less gives way under 1360 px (`.roomy`). Two rows still look finished. On a phone a row is a block with each figure's name beside it, and nothing scrolls sideways.

**In the console** the list's toolbar (`.list-head`) has what it's narrowed by at the start, and its tags, views and export at the end; a section with no filters keeps those on its heading's line. Which columns and how tall the rows are two small icons over the table's end. A row's buttons stay at the table's end, held there from 768 px, and are never volt.

### Overview

Both Homes, earnings, payouts and the console's control room: what matters now first, the figures in one strip (`.figures`, `StatGrid`) and not a box each, then the list that explains them. A renter's Home is starting a session, credit and this month, recent sessions, and the code snippet. A new renter's leads with the three steps to a first job. A host's is titled "Hosting", with Add a laptop.

### Workspace

Booking, a live session, messages, one laptop, one user: from 1200 px the page is the window's height under the header and its panels scroll on their own (`.workspace`). Shorter content is as tall as itself.
- **GPUs** is what's online now, as cards three or four across on a laptop: the GPU's name large, its memory and price next, one quiet line of its speed, reliability and internet, "Free now", and Rent; or the same as a table. The filters are one row, the rest behind "More filters"; with eight laptops or fewer there is only sorting and "Free now", because a filter that hides one of six helps nobody. Up to three compare side by side, the best of each row with a tick and in weight, and a missing figure never counted as a loss. With nothing online it says so, shows the kinds of GPU we take, and offers to tell the renter once when one is free.
- **One GPU** is everything known about it, what it can run and why it can't run the rest, what 1, 4 and 12 hours cost, and Rent. On a phone the price and Rent come before the details.
- **Renting it** keeps the GPU in view with its price; beside it, what to run (only what fits it), then that template's questions in one frame a step (ADR 0022), the budget, and whether to move if its laptop goes offline. On a phone the GPU and "Rent this GPU" are held at the foot. If it goes, or its price rises, while the renter is there, the page says so before they press, shows others, and keeps every file and answer. Looking and uploading hold nothing.
- **A session** follows its state: starting is one band, "Starting on" the GPU they picked, with the real steps as they happen, and no ring or guess at progress; running is a band (time, cost and what it stops at, Stop session) over the GPU's figures and the log; ended is what it made and what it cost, with Run again, and the log open beside it. Nothing is drawn that the log or the session doesn't carry.
- **One laptop** has its state, its figures in a strip, what it's running now, and rows to its price, its sessions and its settings. "Status unknown" is never "offline". Pausing says that a session running is finished first. What was earned so far is read from the server, never counted up on the page.

### Records

A console record: its name as the title (one with no name of its own goes by its kind and the end of its id), its facts down the left on a laptop, staying in sight, each label beside its value (`Facts`, `.record .facts`; two to a row on a phone), and beside them what can be done to it, then a section for each thing it has, apart by space alone. On a laptop a record opens in a panel beside its list.

A console table's rows are 36 px, one line on one middle line; a row of more lines reads from its top. Its actions are one kind of small outlined button at the row's end, whatever they do, never volt. From 1200 px a table too wide for the window wraps its words rather than sliding under them.

## The phone action bar

On a phone, a screen whose next step is used while watching something (Stop session while it runs, Cancel request while starting, Download outputs or Try again once it ends) puts that action at the foot of the screen, in a bar over the tab bar's place. It takes its own place at the end of the page, so it covers nothing and nothing moves when it appears. It holds that one action, a second at most, and a line under it.

## Components

One component for each pattern, on every site (ADR 0059). A screen that builds its own fails lint (`idleo/one-component`); every one is in the component gallery (`/_gallery` on a development server), in every variant and state. The website is its own build and keeps its own.

| Pattern | Component | Where |
| --- | --- | --- |
| Page header: breadcrumbs, the page's one h1 (which names the tab), one line on what it's for, the primary action top right, then filters | `PageHeader` (`dense` in the console), `PageTitle` where a panel holds the title, `Breadcrumbs` | components/ui/Headers.tsx |
| Section header: an h2 (or h3), a line on it, its action | `SectionHeader` | components/ui/Headers.tsx |
| Table: caption, tracked headings, numbers right-aligned in tabular figures | `DataTable`, `DataRow`, `DataCell numeric`; the console's dense table (columns, pins, sorting, saved views, bulk, windowing) on top of it | components/ui/DataTable.tsx, features/admin/Table.tsx |
| Filters | `FilterBar` (a submitted search, or choices that apply at once) | components/ui/FilterBar.tsx |
| Loading, empty, error, stale | skeletons; `EmptyState` (what would be here, and the next step), `ErrorState` (what happened, Try again), `StaleNotice` | components/ui/Skeleton.tsx, States.tsx |
| Form field: label, help, the problem under it | `Field`, `TextArea`, `Select`, `Switch`, `RadioGroup` | components/ui/Field.tsx, Inputs.tsx |
| The action button and its pending state | `Button busy`: disabled at once, so it can't be pressed twice; its spinner only after 300 ms | components/ui/Button.tsx |
| Toast, with Undo | `toast({ message, undo })`, one `Toaster` in each frame | components/ui/Toast.tsx |
| Confirm and sheet | `ConfirmDialog` (what will happen, the button that does it, the way out), `Sheet` | components/ui/Sheet.tsx |
| State chip | `StatusChip`, from the one map in lib/states.ts; `Tag` for a label that isn't a state | components/ui/StatusChip.tsx |
| Key-value list, figures | `KeyValueList` (`columns` or `split`), `StatGrid` and `StatTile` | components/ui/KeyValues.tsx |
| Money, times, counts | `formatMoney`, lib/time.ts, `count()` and `percent()` | lib/money.ts, lib/time.ts, lib/format.ts |

## States and chips

Every state on every site comes from one map (`src/lib/states.ts`): each kind of thing (a session, a laptop, a payout, an appeal…), each code's words and its tone. `StatusChip` draws the tone as a colour and a mark: live is a pulsing dot, success a tick, warning a warning sign, danger a cross, neutral a ring, so a state never rests on colour alone. A screen may say more of the same state ("Paused until 6 pm"), never choose its own colour. The console's words are more exact where the renter's join two states (`exact`).

## Feedback

- Every action answers within 100 ms: the pressed button is disabled at once and shows it's working; its spinner appears only after 300 ms, so a quick answer never flashes it.
- Success is a short toast, with Undo where the action allows it. A problem is never a toast: it's said in plain words where it happened, with what to do next.
- A loading list or panel is a skeleton of the content's own size; nothing jumps when data arrives.

## Formats

- Money: `formatMoney`, in its own currency, grouped as the reader's language does (₹1,23,456.00 in India). Numbers in tables are right-aligned in tabular figures.
- Times: the account's time zone (an admin's too, with UTC on hover: `exactly`); relative ("18 min ago") with the exact time on hover (`RelativeTime`).
- Counts: `count(n, "day")` gives "1 day", "2 days", grouped as the reader's language does; percentages `percent(n)`, a whole number with no space.

## The admin sidebar

Eight groups, in the order an admin's day runs, each showing only the sections this admin may open; the palette and pinned items stay.

| Group | Sections |
| --- | --- |
| Today | Control room, Inbox, Approvals |
| People and hosts | Users, Hosts, Fleet, Invites |
| Sessions | Sessions, Review queue, Images |
| Trust and safety | Reports, Chargebacks, Abuse, Appeals, Tickets |
| Money | Money, Payments, Refunds, Invoices, Payouts, Verification, Clawbacks |
| Books | Ledger, Adjustments, Months, Settlements, Money reports, Tax |
| Platform | Flags, Notices, Audit log |
| Settings | Your access |

The group headings are small and muted; the page you're on is a raised row with an ink bar at its edge; the sidebar keeps to the window's height and scrolls on its own.

## The admin control room

(The product owner, 2026-12-13.) First a strip of up to six equal tiles, each a figure an admin acts on and, as a whole, the way to its list: sessions running, hosts online, the inbox (with what's late in the danger colour), approvals waiting, today's GMV, and reconciliation (a green or red dot: settlements and wallets agree with the ledger, or look at this). Then:
- **Money and the marketplace** side by side: money a compact table (Today, 7 days, 30 days) with figures right-aligned; the marketplace's waiting, booked, time to match and starts that ran as tiles, or one line when nothing was booked in 24 hours, and why sessions failed.
- **Supply and demand:** hosts by GPU model, then the heat maps: each cell only a shade, its number on hover and read out, the models' column one width so a row's name sits by its cells; a map with nothing in it is one line ("No hosts online in the last 7 days").
- **Demand asked, served and missed,** the funnels and health (side by side from 1680 px), and the installs.

The control room's tables are summaries: they have no Columns or Compact rows (`Table`'s `plain`); the console's lists keep them.

## Verbs

One verb for each action, on every site, in buttons, menus and confirms. A button says what it does ("Suspend user", never "Submit" or "OK").

| Say | For | Never |
| --- | --- | --- |
| **Delete** | Erasing something for good: a file, an account | Remove, Erase (but under a legal order) |
| **Remove** | Taking something off a list it can come back to: a laptop, an image, a tag | Delete, Unlink |
| **Revoke** | Ending a key, a code or a sign-in | Delete, Disable |
| **Suspend** / **Lift** | Stopping an account or host until it's lifted | Block, Disable, Unsuspend |
| **Ban** | Suspending for good | Block |
| **Stop** | Ending a session that runs | End, Kill, Terminate |
| **Cancel** | Withdrawing a request that hasn't started | Abort, Stop |
| **Pause** / **Resume** | Hosting, payouts, a kill switch | Disable, Turn off |
| **Approve** / **Turn down** | A request for approval | Accept, Reject, Deny |
| **Refund**, **Waive**, **Reverse** | Giving money back; not charging it; undoing a ledger entry | Return, Forgive, Undo |
| **Add** | Something new in a list of the person's own: a laptop, credit | Create, New |
| **Create** | A key, a code or a view, made and named | Make, Generate |
| **Save** / **Send** | Keeping a change to settings / a message to a person | Submit, Apply, Post |
| **Try again** | Retrying what failed | Retry, Reload |

## Voice

Short, plain sentences. Second person ("your credit"), active voice, no exclamation marks. Copy follows the reference screens: "What do you want to run?", "Rent this GPU", "Starting on RTX 4060 Laptop", "Free now", "Not measured".

**The core words, and never a synonym for them:**

| Word | Means | Never say |
| --- | --- | --- |
| **service** | Something you can run ("Fine-tune a model"): a card on Home, a choice when renting a GPU | product, app, tool |
| **template** | One way to run a service: the image and its settings | image, recipe, preset, environment |
| **session** | One booked run of a template on a host's GPU | job, run, instance, rental, task |
| **credit** | Money in the renter's account, in its currency | balance, funds, wallet, money, coins |
| **host** | A person whose laptop runs sessions, to a renter | provider, node, server, worker |
| **laptop** | A host's own computer, to the host, whatever its shape: "Add a laptop", "This laptop isn't connected" | machine, device, host (to its owner) |
| **output** | A file a session produced, to download | result, artifact, download, file (as the name of the thing) |

A service is something you can run; a template is one way to run it.

The parts of credit have fixed labels too: **Available** (what you can spend now), **On hold** (set aside for sessions that are running or about to), and **Total** (the two together).

## Brand

The product name isn't decided. **IdleO** is the working name.

- The name, the wordmark and the favicon live in one place, `web/src/brand/`, so the final brand is one small change.
- **The wordmark is the name in lowercase** ("idleo") in Inter Display at 600, its i's dot lit: the brand's one mark, with nothing beside it (the product owner, 2026-11-30). Drawn as outlines by `scripts/wordmark-path.py`: one `Wordmark` component, in the app's sidebar, sign-in, the admin console and the public pages, with no image or font to load. Its letters take the text colour around them; the dot is `live`: volt on night, the light theme's darker volt (`#4A7300`) on white. **The lit i alone** is the icon: the favicon, the app icons and the share picture (`public/icon.svg`, drawn by the same script; `scripts/brand-assets.ts` makes the rest), and `BrandMark` where the wordmark is too wide. Emails draw it in text (a dotless i under a volt dot, no images; ADR 0026) and PDFs in their own Inter (the dot in the darker volt). The Windows app and its tray take it with the laptop work. The large, breathing ring of "Finding your GPU" is an animation, not the mark.
- No stock logos or icons stand in for the brand.

## Icons

One set only: **Lucide**, imported one icon at a time. 20 to 22 px in controls and rows, 16 px inline with text, 30 px on a service's card, 1.6 to 1.75 px stroke (2 px for chevrons), coloured with the text they sit beside. A service names its icon by a key from a fixed list (`layers`, `code`, `table`, `cube`, `notebook`, `plug`, `gamepad`, `flask`, `pulse`); `src/lib/service-icons.ts` maps each to its Lucide icon. An icon-only button always has a visible tooltip or an accessible label.

## The website

The signed-out pages (ADR 0029) use the same tokens, type and buttons as the app, in a build of their own: static HTML, no app code, stricter budgets (web/README.md "The public site"). One frame on every page, 1280 px wide with 32 px at the sides: a 60 px header (the pages, Log in, and Get started in the ink's colour, so volt is left for what the page itself asks), and a footer of three short columns and one line.

- **Reading pages** (the docs, the legal pages, security, help) are the Reading pattern: the sibling pages in a list at the left that stays in view, the text at 680 to 720 px, and "On this page" at the right, which follows the scroll. From 1024 px the list and the text, from 1200 px all three; on a phone the two lists are one closed row each, above the text. A legal text's version is its first line; its words are never the design's to change.
- **Prices** are a table with one row a size, the live figure in the row's price when it arrives and "typical" before it, in the visitor's currency, every figure on the page changing together. Two rows still look finished. On a phone a row is a block with each figure's name beside it.
- **The home page, Rent and Earn** are the marketing pages, and the only place type goes past `hero`: the headline is Inter Display, 44 to 84 px with the window. Seven sections at most on the home page, each saying one thing with a real picture of the product beside it: the page's own panels, marked "Example" where their figures are. The heroes of Rent and Earn hold what the visitor came for: the prices, the calculator.
- **The planet** (ADR 0086) is the home page's hero and nowhere else: the world's lights and a few jobs crossing as volt arcs, over a disc the page paints itself. It is dark in either theme, and the page's own colours begin under it. It is drawn in a worker (`planet-worker.ts`), so the page's thread never waits for the graphics process. It draws only while it's on the screen, rests 20 seconds after the pointer last moved, and is a still frame under reduced motion, on a weak device and with Save-Data. The line under it says the lights are an illustration.
- **Nothing else moves by itself:** no pinning, no smooth-scroll library, no reveals, nothing that follows the pointer. A question opens, a button answers a press, a figure changes in place.
- **Weight:** every script the home page ever loads is 60 KB gzipped at most, the planet's included, checked by `scripts/site-size.ts`; the first visit, with its fonts and data, is under 250 KB.
- **What isn't true yet isn't said:** no made-up number, person, customer or review; hosting "opens to everyone after our safety tests" until it does; the Windows app is offered only once the API says there is one.
