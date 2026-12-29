import { themes } from "@/design/tokens";
import type { FromPlanet, ToPlanet } from "./planet-worker";

/** How much wider the canvas is than the planet (site.css). */
const WIDE = 1.2;

/**
 * The home page's planet (ADR 0086), drawn in a worker of its own (planet-worker.ts): a first frame can keep the graphics
 * process busy for hundreds of milliseconds, which the page's thread would otherwise wait out. This side tells it what only
 * the page knows: the planet's size (1.5 pixels a point at most), whether it's on the screen with the tab in view, and that
 * the pointer moved. Starts it, or says it can't: then the page draws the still frame instead, as it does if the worker finds
 * no GPU or the GPU is taken away (`onLost`).
 */
export function startPlanet(host: HTMLElement, onLost: () => void): boolean {
  const canvas = document.createElement("canvas");
  if (!("transferControlToOffscreen" in canvas)) {
    return false;
  }
  const worker = new Worker(new URL("./planet-worker.ts", import.meta.url), { type: "module" });
  const tell = (message: ToPlanet, give: Transferable[] = []) => worker.postMessage(message, give);
  const offscreen = canvas.transferControlToOffscreen();
  const night = themes.dark;
  tell({ canvas: offscreen, cool: night["ink-subtle"], warm: night.ink, volt: night.volt }, [offscreen]);

  let side = 0;
  const fit = () => {
    const pixel = Math.min(devicePixelRatio || 1, 1.5);
    const next = Math.round(host.clientWidth * WIDE * pixel);
    if (next && next !== side) {
      side = next;
      tell({ side, point: pixel * Math.max(0.8, host.clientWidth / 560) });
    }
  };
  let onScreen = false;
  const seen = () => tell({ seen: onScreen && !document.hidden });
  let pointed = 0;
  const moved = () => {
    // Twice a second is plenty for a rest that's 20 seconds off.
    if (performance.now() - pointed > 500) {
      pointed = performance.now();
      tell({ moved: true });
    }
  };
  const resized = new ResizeObserver(fit);
  const shown = new IntersectionObserver(([entry]) => {
    onScreen = entry!.isIntersecting;
    seen();
  });
  const gone = () => {
    resized.disconnect();
    shown.disconnect();
    document.removeEventListener("visibilitychange", seen);
    removeEventListener("pointermove", moved);
    worker.terminate();
    canvas.remove();
    onLost();
  };
  worker.onerror = gone;
  worker.onmessage = ({ data }: MessageEvent<FromPlanet>) => {
    if (data === "gone") {
      gone();
    } else {
      host.setAttribute("data-ready", "live");
    }
  };
  host.append(canvas);
  fit();
  resized.observe(host);
  shown.observe(host);
  document.addEventListener("visibilitychange", seen);
  addEventListener("pointermove", moved, { passive: true });
  return true;
}
