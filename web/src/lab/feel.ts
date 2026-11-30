import { gsap } from "gsap";
import { ScrollTrigger } from "gsap/ScrollTrigger";
import Lenis from "lenis";

/**
 * What the lab's three prototypes share (vite.config.ts, labPages): Lenis's smooth scroll in step with ScrollTrigger, and
 * the hero's magnetic buttons with a volt glow under the cursor.
 */
gsap.registerPlugin(ScrollTrigger);

export const reduced = matchMedia("(prefers-reduced-motion: reduce)").matches;

export function smoothScroll(): Lenis | null {
  if (reduced) {
    return null;
  }
  const lenis = new Lenis({ lerp: 0.085 });
  lenis.on("scroll", () => ScrollTrigger.update());
  gsap.ticker.add((time) => lenis.raf(time * 1000));
  gsap.ticker.lagSmoothing(0);
  return lenis;
}

export function magneticButtons(): void {
  for (const button of document.querySelectorAll<HTMLElement>(".lab-button")) {
    const x = gsap.quickTo(button, "x", { duration: 0.6, ease: "power3.out" });
    const y = gsap.quickTo(button, "y", { duration: 0.6, ease: "power3.out" });
    button.addEventListener("pointermove", (event) => {
      const box = button.getBoundingClientRect();
      button.style.setProperty("--gx", `${event.clientX - box.left}px`);
      button.style.setProperty("--gy", `${event.clientY - box.top}px`);
      if (!reduced) {
        x((event.clientX - box.left - box.width / 2) * 0.3);
        y((event.clientY - box.top - box.height / 2) * 0.4);
      }
    });
    button.addEventListener("pointerleave", () => {
      x(0);
      y(0);
    });
  }
}

/** The pointer, in -1…1 across the window, eased: what the art leans toward. */
export function pointer(): { x: number; y: number; tx: number; ty: number } {
  const state = { x: 0, y: 0, tx: 0, ty: 0 };
  addEventListener("pointermove", (event) => {
    state.tx = (event.clientX / innerWidth) * 2 - 1;
    state.ty = -((event.clientY / innerHeight) * 2 - 1);
  });
  gsap.ticker.add(() => {
    state.x += (state.tx - state.x) * 0.06;
    state.y += (state.ty - state.y) * 0.06;
  });
  return state;
}

export { gsap, ScrollTrigger };
