# 0086. A light home page

- **Status:** Accepted (supersedes ADR 0063)
- **Date:** 2026-12-27

## Context

ADR 0063 gave the home page, Rent and Earn a motion build of their own: a full-window 3D scene drawn all the way down the
page, pinned scrolling, a laptop modelled in code, and smooth scrolling in place of the browser's, on three.js, GSAP and
Lenis. The home page had twelve sections over 21 window-heights, and its motion was some 230 KB gzipped, reported and never
tested. The product owner opened it on his laptop and found it heavy. It was: with the CPU at a quarter
of its speed the page stalled for over half a second twice as it loaded, and it drew some 2,000 times a second whether or not
anything it drew was in view.

## Decision

- **Seven sections, on the browser's own scroll:** the planet; how it works, in three steps with the product's own panels;
  the GPUs and their prices; how a job is sealed in, as one still drawing; what a laptop could earn; the code; the questions
  and the last way in. Nothing is pinned and nothing waits to be revealed, so no word is ever missed by scrolling fast.
- **The planet stays,** as the brand's picture, in the home page's hero alone. It is one WebGL program of ours
  (`web/src/motion/planet.ts`) with no library: a light for each of 4,086 places where people live and seven arcs, over a
  dark disc the page paints itself. It moves only while it's on the screen and the tab in view, at 30 frames a second and 1.5
  pixels a point at most, and rests 20 seconds after the pointer last moved. Reduced motion, Save-Data, two cores or two
  gigabytes, no GPU, or a GPU taken away get the same lights drawn once on a 2D canvas (`still.ts`).
- **Its size is tested.** `web/scripts/site-size.ts` counts every script the home page ever loads, the planet's included,
  and fails over 60 KB gzipped. It is still a build of its own (`vite.motion.config.ts`), loaded once the page has painted
  and the browser is idle, from the site's own origin; the page is whole without it.
- **No border is drawn,** so India's official outline and its places left the repository with the scene that used them. The
  lights are GeoNames' (CC BY 4.0), credited under the planet; `scripts/world.py` makes them.
- **Rent and Earn load no motion.** Their heroes hold what the visitor came for: the prices, and the calculator.
- three.js, GSAP and Lenis are no longer dependencies.

## Alternatives considered

- **Trimming ADR 0063's scene.** three.js alone is 133 KB gzipped, over twice what the page may now load in all.
- **A film or a picture of the planet.** A film of that size weighs more than the program and can't follow the theme's tokens
  or a sharp screen; a picture is what reduced motion already gets, drawn from the same lights.
- **No planet.** The lightest, but the picture is what people remember of the page, and it costs under 15 KB.

## Consequences

- Measured the same way before and after, on the built site at 1440 × 789 (`first visit` is everything fetched, fonts and
  data included):

  |                                                           | Before              | After                                                           |
  | --------------------------------------------------------- | ------------------- | --------------------------------------------------------------- |
  | Every script, gzipped                                     | 238 KB              | 33 KB                                                           |
  | The whole first visit                                     | 301 KB              | 74 KB                                                           |
  | Tasks over 50 ms at a quarter of the CPU's speed, loading | 2 (501 and 555 ms)  | none in four loads of five; 118 ms at worst on a cold first one |
  | The same, scrolling the page                              | 3 (127 ms at worst) | none                                                            |
  | Frames a second, scrolling at that speed                  | 57                  | 60                                                              |
  | Drawn in 3 seconds with the hero off the screen           | 5,818 calls         | 0                                                               |
  | Drawn in 3 seconds after 25 seconds untouched             | 5,940 calls         | 0                                                               |
  | The page's length, in windows                             | 21.3                | 5.3                                                             |

- The website's tone changes: structure and space instead of depth and movement. A new section has to earn its place among
  seven, and a new library has 60 KB to fit in, with everything else.
- The live planet needs a real GPU to be tested: `e2e/sweep/landing.spec.ts` with `SWEEP_GPU=1`, on a Mac.
