import { alive } from "./alive";
import styles from "./motion.css?url";
import type { FieldMode } from "./india";

/**
 * The marketing pages' motion (web/DESIGN.md "Marketing expression"), its own build (vite.motion.config.ts), loaded by
 * src/site/islands/motion.ts once the page has painted, as a module script that starts as soon as it runs. It draws each night band's light field (three.js, its own chunk)
 * or, for reduced motion and weak GPUs, its still frame, and, unless motion is reduced, the smooth scroll, the reveals,
 * the pinned story and sandbox, the typing and the pointer's glints (GSAP and Lenis, another chunk, on the visitor's first move). It only adds to a page that is
 * whole without it.
 */
export interface MotionOptions {
  reduced: boolean;
  /** A fine pointer, and motion not reduced: the panels and the calls to action catch the light where it is. */
  pointer: boolean;
  /** What the GPU is worth: the live field with the pointer (`full`), without it and lighter (`lite`), or the still frame. */
  tier: "full" | "lite" | "still";
}

/**
 * The quick check of what the device can do: no WebGL 2, a software renderer, Save-Data, two cores or two gigabytes get
 * the still frame; so does reduced motion. (A phone in low-power mode that can't hold 30 frames a second is caught by the
 * field itself, which then hands over to the still frame.)
 */
function capability(): MotionOptions {
  const reduced = matchMedia("(prefers-reduced-motion: reduce)").matches;
  const fine = matchMedia("(hover: hover) and (pointer: fine)").matches;
  const options: MotionOptions = { reduced, pointer: fine && !reduced, tier: "still" };
  const nav = navigator as Navigator & { deviceMemory?: number; connection?: { saveData?: boolean } };
  if (
    reduced ||
    nav.connection?.saveData ||
    (nav.hardwareConcurrency || 4) <= 2 ||
    (nav.deviceMemory ?? 8) <= 2
  ) {
    return options;
  }
  const gl = document.createElement("canvas").getContext("webgl2", { failIfMajorPerformanceCaveat: true });
  if (!gl) {
    return options;
  }
  const info = gl.getExtension("WEBGL_debug_renderer_info");
  const renderer = info ? String(gl.getParameter(info.UNMASKED_RENDERER_WEBGL)) : "";
  gl.getExtension("WEBGL_lose_context")?.loseContext();
  if (!/swiftshader|llvmpipe|softpipe|software|basic render/i.test(renderer)) {
    options.tier = fine ? "full" : "lite";
  }
  return options;
}

function stylesheet(): Promise<void> {
  return new Promise((resolve) => {
    const link = document.createElement("link");
    link.rel = "stylesheet";
    link.href = styles;
    link.onload = () => resolve();
    link.onerror = () => resolve();
    document.head.appendChild(link);
  });
}

/**
 * The still frame, drawn once its module arrives. One that never does (the reader went on to another page first, which
 * Firefox ends the download for) leaves the page as it was built: whole, without the picture.
 */
async function still(host: HTMLElement, mode: FieldMode): Promise<void> {
  const loaded = await import("./still").catch(() => null);
  loaded?.drawStill(host, mode);
}

/**
 * The home page's journey, on its fixed stage: the live scene for a capable GPU, and while it runs the page's own
 * figures for each stop step aside (html[data-journey="on"]); otherwise, or if it can't keep up, the still frame of India
 * in the hero, and the figures stay.
 */
function journey(stage: HTMLElement, options: MotionOptions): void {
  const root = document.documentElement;
  const fallback = () => {
    delete root.dataset.journey;
    const hero = document.querySelector<HTMLElement>("[data-still]");
    if (hero) {
      void still(hero, "hero");
    }
  };
  if (options.tier === "still") {
    fallback();
    return;
  }
  let starts = 0;
  const begin = async () => {
    const { startJourney } = await import("./journey");
    starts += 1;
    const run = startJourney(stage, {
      lite: options.tier === "lite",
      onSlow: () => {
        run.stop();
        fallback();
      },
      // Once more each time it's back in view, where the scroll is; a GPU that keeps going away gets the still frame.
      onLost: () => {
        run.stop();
        if (starts > 3) {
          fallback();
        } else {
          whenSeen(() => void begin().catch(fallback));
        }
      },
    });
    root.dataset.journey = "on";
  };
  begin().catch(fallback);
}

/** Now, if the tab is in view, or as soon as it is. */
function whenSeen(run: () => void): void {
  if (!document.hidden) {
    run();
    return;
  }
  document.addEventListener("visibilitychange", () => whenSeen(run), { once: true });
}

/** One night band's art: drawn when it comes near the screen, so a band far down the page costs nothing until then. */
function art(host: HTMLElement, options: MotionOptions): void {
  if (host.dataset.field === "journey") {
    journey(host, options);
    return;
  }
  const mode: FieldMode = host.dataset.field === "calm" ? "calm" : "hero";
  const draw = async () => {
    if (options.tier === "still") {
      await still(host, mode);
      return;
    }
    try {
      const { startField } = await import("./field");
      const field = startField(host, {
        mode,
        interactive: options.tier === "full",
        lite: options.tier === "lite",
        onSlow: () => {
          field.stop();
          void still(host, mode);
        },
      });
    } catch {
      await still(host, mode);
    }
  };
  const near = new IntersectionObserver(
    ([entry]) => {
      if (entry?.isIntersecting) {
        near.disconnect();
        void draw();
      }
    },
    { rootMargin: "50% 0px" },
  );
  near.observe(host);
}

/**
 * The feel (smooth scroll, pinning, reveals, the glints) matters only once the visitor moves, so it loads on the first
 * scroll, wheel or pointer movement: a visit that only reads, or a lab measuring the page, never pays for it. None of
 * these is an interaction that waits on the page (a tap or a key), so its loading never delays one.
 */
function feelOnFirstMove(options: MotionOptions): void {
  const moves = ["scroll", "wheel", "pointermove"] as const;
  const go = () => {
    for (const move of moves) {
      removeEventListener(move, go);
    }
    void import("./feel").then(
      ({ startFeel }) => startFeel(options),
      () => undefined,
    );
  };
  for (const move of moves) {
    addEventListener(move, go, { passive: true });
  }
}

function start(): void {
  const options = capability();
  const root = document.documentElement;
  void stylesheet().then(() => {
    root.dataset.motion = "on";
    for (const host of document.querySelectorAll<HTMLElement>("[data-field]")) {
      art(host, options);
    }
    if (!options.reduced) {
      alive();
      feelOnFirstMove(options);
    }
  });
}

start();
