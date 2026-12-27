# 0063. The website's motion build

- **Status:** Superseded by 0086
- **Date:** 2026-11-30

## Context

The website's home page, Rent and Earn (web/DESIGN.md "Marketing expression") carry a live WebGL map of India made of
points of light, pinned scroll storytelling, an exploded view of the sandbox, a custom cursor and magnetic buttons. That
takes three.js, GSAP with ScrollTrigger and SplitText, and Lenis: about 700 KB of script, 193 KB gzipped.

The public site is its own build (ADR 0029), with two limits that hold it to a fast first paint:
`web/scripts/site/bundle.test.ts` keeps every script and style sheet the site build writes under 60 KB, and
`web/scripts/site-size.ts` keeps each page's first load under 80 KB. Its pages are static HTML that must be whole with no
script at all, served under a Content Security Policy that allows scripts from the site's own origin only. Putting the
libraries in that build would break the 60 KB limit tenfold, and loading them from a CDN would add a script origin.

## Decision

The motion is a **build of its own**: `web/vite.motion.config.ts` builds `web/src/motion/` (the light field, its still
frame, the scroll and cursor feel, and their style sheet) into `dist-site-motion/`, which `pnpm build:site` runs and
`web/scripts/build-site.ts` copies to `/site-assets/motion/` beside the site's own files. It is part of the web image (the
image's build runs `pnpm build:site`), served by the same nginx with the same hashed, year-long caching, from the site's
own origin, so every site's CSP stays as it is.

- **It loads after first paint.** `build-site.ts` names the motion entry in the body's `data-motion`, on the pages that
  use it. The site's small loader, `src/site/islands/motion.ts`, adds it as a module script once the page has loaded and
  the browser is idle (within two seconds on a browser that is never idle). The entry decides what the device can do,
  loads its style sheet, and only then fetches the field (three.js), or its still frame, for each night band as it nears
  the screen. The feel (GSAP and Lenis) loads on the visitor's first scroll, wheel or pointer movement, unless motion is
  reduced, and sets itself up in short tasks: a visit that only reads never pays for it, and none of those events is an
  interaction that waits on the page.
- **The page works without it.** The text, the actions, the prices, the estimate and the questions are all in the page
  and its small scripts. If the motion files fail to load, nothing changes; there is no error state to show.
- **It degrades to a still.** Reduced motion, no WebGL 2, a software renderer, Save-Data, two cores or two gigabytes get a
  still 2D drawing of the map and no smooth scroll, pinning or cursor; a field that can't hold about 30 frames a second
  hands over to the same still.
- **The home page is one journey.** On the home page the build draws a single scene on a fixed stage behind the page
  (`src/motion/journey.ts`): Earth at night (since ADR 0066; India alone before), down to India and into Bengaluru to one host's laptop (`src/motion/laptop.ts`,
  built in code), its lid opening and its sealed layers separating, and back up to Earth. The page's sections are its
  stops (`data-stop`), so the story is told by the page's own words and panels, each of which is whole without the scene.
- **The map is India's official outline.** `src/motion/outline.ts` is Natural Earth's 1:10m Admin 0 countries in India's
  point of view (`ne_10m_admin_0_countries_ind`, public domain, naturalearthdata.com), which follows the boundaries as the
  Survey of India shows them, the whole of Jammu and Kashmir and Ladakh included; simplified to 0.03° (Douglas-Peucker),
  the mainland and its islands. An inaccurate map of India is a legal and reputational problem in India; this file is
  never redrawn by hand.
- **Its lights are spread as India's people are.** `src/motion/places.gen.ts` is every place in India that GeoNames
  counts at 1,000 people or more (`cities1000`, 7,244 places, CC BY 4.0, geonames.org; taken 2026-12-01), its position
  rounded to 0.02° and its population to a quarter of a doubling, written by `scripts/places.py`. The field
  (`src/motion/india.ts`, `lights`) lays a fine grid over the land, thinned and dimmed where few people live, and adds a
  light for every so many people in each place, spread over its breadth and brighter toward its core; each city of
  200,000 or more has a soft glow of its size. Where lights crowd, each gives a share of the light, so a big city's core
  is bright but never a clipped white blob. The licence asks for credit: the line under every field names GeoNames and
  the licence. Natural Earth's populated places (public domain) were the first choice, but hold only 214 places in
  India, too few for a field of small lights.
- **The globe is the world's people, with no borders** (ADR 0066). `src/motion/world.gen.ts` is every place in the world that
  GeoNames counts at 1,000 people or more, gathered into 9,532 points of 0.75° (`scripts/world.py`, taken 2026-12-08), each at
  the middle of its people, so none is out at sea. `src/motion/globe.ts` draws it for the journey and for the Rent and Earn
  pages. It has no country's border, so the only one the website draws is India's official outline.
- **It uses the shared design tokens.** It imports `src/design/tokens.ts` and reads the page's CSS variables; it copies
  no colour or size.
- **Its size is reported, not tested.** With the journey it is 821.2 KB raw, 232.7 KB gzipped: three.js 133 KB, GSAP and
  Lenis 54 KB, the map with its places 27.1 KB, the journey with the laptop 9.1 KB, and the rest under 4 KB each. The 60 KB limit covers the site's own build only, and says so.

## Alternatives considered

- **The libraries in the site build, loaded lazily.** Simplest to wire, but the 60 KB limit counts every file the build
  writes, lazy or not; raising it would let the site's own scripts grow unnoticed.
- **A CDN for three.js, GSAP and Lenis.** No build to keep, but a new script origin in every site's CSP, a third party able
  to change what runs on the page, and no version pinned by our own hashes.
- **CSS and 2D canvas only.** Smallest, but the brief's live, pointer-reactive light field and pinned storytelling at
  60 fps aren't reachable without WebGL and a scroll timeline.

## Consequences

- The site's first load and LCP are unchanged by the motion; the 60 KB limit still guards the site's own build. The
  blocking time Lighthouse measures is too: with the CPU slowed 12 times, the home page, Rent and Earn measure 0 ms.
- Nothing tests the motion build's size, so a growth in it is seen only when someone reports it. Open question: whether it
  should get a budget of its own.
- Two builds to keep in step: `build-site.ts` fails the build if the motion manifest has no entry.
- The live field's smoothness depends on the visitor's GPU; it is measured by hand (Chrome on the Mac, and DevTools with 4×
  CPU throttling), not in CI, where headless Chrome has no GPU and gets the still frame.
- 2026-12-13, the product owner: the custom cursor and the magnetic buttons are gone; the pointer is the system's, as the
  browser draws it (the hand on links). The panels' hairlines and the calls to action still catch the light where it is.
