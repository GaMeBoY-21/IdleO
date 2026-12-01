import { gsap } from "gsap";
import { ScrollTrigger } from "gsap/ScrollTrigger";
import { SplitText } from "gsap/SplitText";
import Lenis from "lenis";
import { layers, layout, marketing } from "@/design/tokens";
import type { MotionOptions } from "./index";

/**
 * How the marketing pages feel (web/DESIGN.md "Marketing expression"), when motion isn't reduced: Lenis's smooth scroll in
 * step with GSAP's ScrollTrigger; headlines revealed line by line and blocks rising as they enter; the hero parting as you
 * leave it and parallax depth; the story and the sandbox pinned on a wide screen; the code typing itself in; the custom
 * cursor and the magnetic buttons under a fine pointer. Everything moves by transform and opacity. A part already on the
 * screen when this starts is left as it is, and pinning, which makes a section taller, is only switched on for a section
 * below the screen, so nothing the reader sees ever moves.
 */
gsap.registerPlugin(ScrollTrigger, SplitText);

const EASE = "expo.out";
const REVEAL = marketing.reveal / 1000;

/** Below the fold: not yet seen, so it can start hidden. */
const below = (element: Element, margin = 0.92) => element.getBoundingClientRect().top > innerHeight * margin;

/** A wide, landscape screen tall enough for a pinned section's steps: the story and the sandbox pin. */
const wide = () => innerWidth >= layout.breakpoints.md && innerWidth > innerHeight && innerHeight >= 700;

/** Frame-rate independent easing: the share of the gap closed in `dt` seconds at a rate per 60 fps frame. */
const follow = (rate: number, dt: number) => 1 - Math.pow(1 - rate, dt * 60);

function smoothScroll(): void {
  const lenis = new Lenis({ lerp: 0.1, smoothWheel: true });
  lenis.on("scroll", () => ScrollTrigger.update());
  gsap.ticker.add((time) => lenis.raf(time * 1000));
  gsap.ticker.lagSmoothing(0);
}

function reveals(): void {
  for (const element of document.querySelectorAll<HTMLElement>("[data-reveal]")) {
    if (!below(element)) {
      continue;
    }
    const targets = element.dataset.reveal === "stagger" ? [...element.children] : [element];
    gsap.from(targets, {
      y: 48,
      opacity: 0,
      duration: REVEAL,
      ease: EASE,
      stagger: 0.08,
      scrollTrigger: { trigger: element, start: "top 88%", once: true },
    });
  }
  void document.fonts.ready.then(() => {
    for (const heading of document.querySelectorAll<HTMLElement>("[data-lines]")) {
      if (!below(heading)) {
        continue;
      }
      // On a phone a heading arrives while the scroll hands one stop to the next: it comes whole, by fading and rising,
      // since a line rising out of its mask, caught mid-way in a quick scroll, reads as struck through.
      if (innerWidth < layout.breakpoints.md) {
        gsap.from(heading, {
          y: 24,
          opacity: 0,
          duration: REVEAL,
          ease: EASE,
          scrollTrigger: { trigger: heading, start: "top 92%", once: true },
        });
        continue;
      }
      SplitText.create(heading, {
        type: "lines",
        mask: "lines",
        autoSplit: true,
        // The tween is returned so SplitText can undo it when it splits again on a resize.
        // eslint-disable-next-line @typescript-eslint/no-misused-promises -- a tween is thenable, not a promise
        onSplit: (split) =>
          gsap.from(split.lines, {
            yPercent: 110,
            duration: REVEAL,
            ease: EASE,
            stagger: 0.09,
            scrollTrigger: { trigger: heading, start: "top 88%", once: true },
          }),
      });
    }
  });
}

function depth(): void {
  const hero = document.querySelector<HTMLElement>("[data-hero]");
  if (hero) {
    const scrub = { trigger: hero, start: "top top", end: "bottom top", scrub: true };
    const content = hero.querySelector("[data-hero-content]");
    if (content) {
      gsap.to(content, { y: -96, opacity: 0, ease: "none", scrollTrigger: scrub });
    }
    const art = hero.querySelector("[data-field]");
    if (art) {
      gsap.to(art, { y: 160, scale: 1.06, ease: "none", scrollTrigger: scrub });
    }
  }
  // Panels drift at their own pace against the page.
  for (const panel of document.querySelectorAll<HTMLElement>(".mk-panel")) {
    if (panel.closest("[data-stage], .mk-stack-view")) {
      continue;
    }
    gsap.fromTo(
      panel,
      { y: 24 },
      {
        y: -24,
        ease: "none",
        scrollTrigger: { trigger: panel, start: "top bottom", end: "bottom top", scrub: true },
      },
    );
  }
}

/** The story: pinned, scrolling walks through every step of every path, lighting its panel. */
function story(section: HTMLElement): void {
  const steps = [...section.querySelectorAll<HTMLElement>("[data-step]")];
  const sticky = section.querySelector<HTMLElement>(".mk-story-sticky");
  // Pinning makes the section taller from its sticky part down, so only while that part is still below the screen.
  if (!wide() || !sticky || !below(sticky, 1) || steps.length === 0) {
    return;
  }
  section.style.setProperty("--steps", String(steps.length));
  section.classList.add("is-pinned");
  const progress = section.querySelector<HTMLElement>("[data-progress]");
  let active = -1;
  const show = (index: number) => {
    if (index === active) {
      return;
    }
    active = index;
    const step = steps[index]!;
    const path = step.closest<HTMLElement>("[data-path]")!;
    for (const each of section.querySelectorAll<HTMLElement>("[data-path]")) {
      each.toggleAttribute("data-current", each === path);
    }
    for (const each of steps) {
      each.toggleAttribute("data-current", each === step);
    }
    const stage = path.querySelector<HTMLElement>("[data-stage]");
    if (stage) {
      const panel = Number(step.dataset.panelIndex ?? 0);
      stage.dataset.active = String(panel);
      const local = [...path.querySelectorAll("[data-step]")].indexOf(step);
      stage.dataset.stepFocus = String(local);
      stage.querySelectorAll<HTMLElement>("[data-panel]").forEach((each, i) => {
        each.dataset.place = i < panel ? "before" : i === panel ? "current" : "after";
        each.toggleAttribute("data-lit", i === panel);
      });
    }
  };
  show(0);
  ScrollTrigger.create({
    trigger: section,
    start: "top top",
    end: "bottom bottom",
    onUpdate: (self) => {
      show(Math.min(steps.length - 1, Math.floor(self.progress * steps.length)));
      if (progress) {
        progress.style.transform = `scaleX(${self.progress})`;
      }
    },
  });
}

/** The sandbox: pinned, the layers part in 3D as you scroll, hold, then close back together. */
function sandbox(section: HTMLElement): void {
  const layers = [...section.querySelectorAll<HTMLElement>("[data-layer]")];
  const labels = [...section.querySelectorAll<HTMLElement>("[data-layer-label]")].sort(
    (a, b) => Number(a.dataset.layerLabel) - Number(b.dataset.layerLabel),
  );
  const stack = section.querySelector<HTMLElement>(".mk-stack");
  if (!wide() || !below(section, 1) || layers.length === 0 || !stack) {
    return;
  }
  section.classList.add("is-pinned");
  const gap = Number.parseFloat(getComputedStyle(stack).getPropertyValue("--layer-gap")) || 52;
  const closed = (index: number) => index * 6;
  const open = (index: number) => index * gap * 1.5;
  gsap.set(layers, { z: closed });
  gsap.set(labels, { opacity: 0.3 });
  const timeline = gsap.timeline({
    scrollTrigger: { trigger: section, start: "top top", end: "bottom bottom", scrub: 0.6 },
  });
  timeline
    .to({}, { duration: 0.15 })
    .to(layers, { z: open, duration: 1, ease: "power2.inOut", stagger: 0.05 })
    .to(labels, { opacity: 1, duration: 0.5, stagger: 0.1 }, "<0.2")
    .to(stack, { rotateZ: -30, duration: 1.2, ease: "none" }, "<")
    .to({}, { duration: 0.5 })
    .to(layers, { z: closed, duration: 1, ease: "power2.inOut", stagger: { each: 0.05, from: "end" } })
    .to(labels, { opacity: 0.3, duration: 0.4 }, "<");
}

/** The code types itself in, a line at a time, when it comes into view. */
function typing(): void {
  for (const block of document.querySelectorAll<HTMLElement>("[data-type]")) {
    if (!below(block)) {
      continue;
    }
    const lines = [...block.querySelectorAll<HTMLElement>(".mk-code-line")];
    gsap.set(lines, { clipPath: "inset(0 100% 0 0)" });
    const timeline = gsap.timeline({ paused: true });
    for (const line of lines) {
      const length = Math.max(1, line.textContent.length);
      timeline.to(line, {
        clipPath: "inset(0 0% 0 0)",
        duration: Math.min(0.9, length * 0.018),
        ease: `steps(${length})`,
      });
    }
    ScrollTrigger.create({
      trigger: block,
      start: "top 75%",
      once: true,
      onEnter: () => void timeline.play(),
    });
  }
}

/** The cursor: a dot and a ring that follow with easing, grow over what can be pressed and soften over panels. */
function cursor(): void {
  const root = document.createElement("div");
  root.className = "mk-cursor";
  root.setAttribute("aria-hidden", "true");
  root.style.zIndex = String(layers.above);
  const ring = document.createElement("div");
  ring.className = "mk-cursor-ring";
  const dot = document.createElement("div");
  dot.className = "mk-cursor-dot";
  root.append(ring, dot);
  document.body.appendChild(root);
  document.documentElement.classList.add("has-cursor");

  let x = innerWidth / 2;
  let y = innerHeight / 2;
  let ringX = x;
  let ringY = y;
  let dotX = x;
  let dotY = y;
  let lit: HTMLElement | null = null;
  window.addEventListener(
    "pointermove",
    (event) => {
      if (event.pointerType !== "mouse") {
        return;
      }
      x = event.clientX;
      y = event.clientY;
      root.dataset.visible = "";
      if (lit) {
        const rect = lit.getBoundingClientRect();
        lit.style.setProperty("--mx", `${x - rect.left}px`);
        lit.style.setProperty("--my", `${y - rect.top}px`);
      }
    },
    { passive: true },
  );
  document.documentElement.addEventListener("pointerleave", () => delete root.dataset.visible);
  window.addEventListener("pointerdown", () => (root.dataset.down = ""));
  window.addEventListener("pointerup", () => delete root.dataset.down);
  document.addEventListener("pointerover", (event) => {
    const target = event.target as Element;
    const typing = target.closest(
      "input:not([type=radio]):not([type=range]), textarea, select, [contenteditable=true]",
    );
    const pressable = target.closest("a, button, summary, label, [role=button]");
    const panel = target.closest<HTMLElement>("[data-cursor=panel]");
    root.dataset.state = typing ? "text" : pressable ? "press" : panel ? "panel" : "";
    if (panel !== lit) {
      lit?.removeAttribute("data-lit");
      lit?.style.removeProperty("--mx");
      lit = panel;
      lit?.setAttribute("data-lit", "");
    }
  });
  gsap.ticker.add((_, delta) => {
    const dt = delta / 1000;
    const ease = follow(marketing.cursorFollow, dt);
    ringX += (x - ringX) * ease;
    ringY += (y - ringY) * ease;
    dotX += (x - dotX) * follow(0.6, dt);
    dotY += (y - dotY) * follow(0.6, dt);
    ring.style.transform = `translate3d(${ringX}px, ${ringY}px, 0)`;
    dot.style.transform = `translate3d(${dotX}px, ${dotY}px, 0)`;
  });
}

/** Primary buttons lean toward the pointer, and spring back. */
function magnetic(): void {
  for (const button of document.querySelectorAll<HTMLElement>("[data-magnetic]")) {
    const toX = gsap.quickTo(button, "x", { duration: 0.6, ease: "power3.out" });
    const toY = gsap.quickTo(button, "y", { duration: 0.6, ease: "power3.out" });
    let centre = { x: 0, y: 0 };
    button.addEventListener("pointerenter", () => {
      const rect = button.getBoundingClientRect();
      centre = {
        x: rect.left + rect.width / 2 - Number(gsap.getProperty(button, "x")),
        y: rect.top + rect.height / 2 - Number(gsap.getProperty(button, "y")),
      };
    });
    button.addEventListener("pointermove", (event) => {
      toX((event.clientX - centre.x) * 0.3);
      toY((event.clientY - centre.y) * 0.4);
      const rect = button.getBoundingClientRect();
      button.style.setProperty("--gx", `${event.clientX - rect.left}px`);
      button.style.setProperty("--gy", `${event.clientY - rect.top}px`);
    });
    button.addEventListener("pointerleave", () => {
      toX(0);
      toY(0);
    });
  }
}

/**
 * The closing headline (`[data-lit]`), its letters lit in volt where the cursor is and lifted a little toward it: the one
 * place on the site that does it. The heading keeps its words for screen readers; the letters are only drawn.
 */
function lit(): void {
  const heading = document.querySelector<HTMLElement>("[data-lit]");
  if (!heading) {
    return;
  }
  const words = heading.textContent.trim().split(/\s+/);
  heading.setAttribute("aria-label", words.join(" "));
  heading.textContent = "";
  const letters: HTMLElement[] = [];
  words.forEach((word, index) => {
    const holder = document.createElement("span");
    holder.className = "lit-word";
    holder.setAttribute("aria-hidden", "true");
    for (const char of Array.from(word)) {
      const letter = document.createElement("span");
      letter.textContent = char;
      holder.appendChild(letter);
      letters.push(letter);
    }
    heading.appendChild(holder);
    if (index < words.length - 1) {
      heading.appendChild(document.createTextNode(" "));
    }
  });
  let px = -9999;
  let py = -9999;
  addEventListener("pointermove", (event) => {
    px = event.clientX;
    py = event.clientY;
  });
  const lifts = letters.map((letter) => gsap.quickTo(letter, "y", { duration: 0.5, ease: "power3.out" }));
  gsap.ticker.add(() => {
    const box = heading.getBoundingClientRect();
    if (box.bottom < 0 || box.top > innerHeight) {
      return;
    }
    letters.forEach((letter, i) => {
      const rect = letter.getBoundingClientRect();
      letter.style.setProperty("--lx", `${px - rect.left}px`);
      letter.style.setProperty("--ly", `${py - rect.top}px`);
      const near = Math.exp(
        -((px - rect.left - rect.width / 2) ** 2 + (py - rect.top - rect.height / 2) ** 2) / 2 / 160 ** 2,
      );
      lifts[i]!(-near * rect.height * 0.06);
    });
  });
}

/** A moment for the browser between setting up one part and the next, so none is a long task on a slow phone. */
const breathe = () => new Promise<void>((resolve) => setTimeout(resolve, 0));

export async function startFeel(options: MotionOptions): Promise<void> {
  smoothScroll();
  for (const section of document.querySelectorAll<HTMLElement>("[data-story]")) {
    story(section);
  }
  for (const section of document.querySelectorAll<HTMLElement>("[data-sandbox]")) {
    sandbox(section);
  }
  await breathe();
  reveals();
  await breathe();
  depth();
  typing();
  if (options.cursor) {
    cursor();
    magnetic();
    lit();
  }
  await breathe();
  ScrollTrigger.refresh();
}
