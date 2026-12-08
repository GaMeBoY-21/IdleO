import { themes } from "@/design/tokens";
import { random, type FieldMode } from "./india";
import { direction, WORLD_CITIES, worldLights } from "./world";

/**
 * The light field's still frame (web/DESIGN.md "Marketing expression"): Earth at night drawn once on a 2D canvas, a few
 * laptops awake in volt and the arcs that woke them, for reduced motion, a weak GPU or none. It never moves; it is drawn
 * again only when its box changes size. Thousands of lights take a slow phone a quarter of a second, so they're drawn a few
 * milliseconds at a time, out of sight, and shown once they're all there: the page answers a tap all along.
 */
const night = themes.dark;

/** A colour token with an alpha, for the canvas: the token's six hex digits and two more. */
const rgba = (token: string, alpha: number): string =>
  `${token}${Math.round(Math.min(1, Math.max(0, alpha)) * 255)
    .toString(16)
    .padStart(2, "0")}`;

/** How long a slice of the drawing may take before the page has its turn. */
const SLICE_MS = 4;

/** Runs the steps a slice at a time; false when `stopped` said so before they were done. */
async function inSlices(steps: Iterator<void>, stopped: () => boolean): Promise<boolean> {
  for (;;) {
    const until = performance.now() + SLICE_MS;
    do {
      if (steps.next().done) {
        return true;
      }
    } while (performance.now() < until);
    await new Promise((resolve) => setTimeout(resolve, 0));
    if (stopped()) {
      return false;
    }
  }
}

export function drawStill(host: HTMLElement, mode: FieldMode): { stop: () => void } {
  const calm = mode === "calm";
  const canvas = document.createElement("canvas");
  canvas.setAttribute("aria-hidden", "true");
  host.appendChild(canvas);
  // Asia, Africa and Europe in view.
  const face = [62, 18] as const;
  const seen: { heat: number; at: [number, number, number] }[] = [];
  const cities = WORLD_CITIES.map(([lon, lat]) => direction(lon, lat, face)).filter((city) => city[2] > 0.3);

  /** The lights on the side in view, worked out once: a step is a few dozen of them. */
  function* look(): Generator<void> {
    let done = 0;
    for (const light of worldLights(0.4)) {
      const at = direction(light.lon, light.lat, face);
      if (at[2] > 0.08) {
        seen.push({ heat: light.heat, at });
      }
      if (++done % 32 === 0) {
        yield;
      }
    }
  }

  function* paint(page: HTMLCanvasElement, context: CanvasRenderingContext2D): Generator<void> {
    const ratio = Math.min(window.devicePixelRatio || 1, 2);
    const width = host.clientWidth;
    const height = host.clientHeight;
    page.width = Math.round(width * ratio);
    page.height = Math.round(height * ratio);
    context.setTransform(ratio, 0, 0, ratio, 0, 0);
    // The home page's is drawn over the planet the page itself paints (`.jr-hero-art`, site.css): the same place and size.
    const disc = calm ? null : host.parentElement?.querySelector<HTMLElement>("[data-planet]");
    // Rent's and Earn's, where their live one is (src/motion/field.ts): beside the headline, or above it on a phone.
    const wide = width / height > 1.15;
    const radius = disc
      ? disc.offsetWidth / 2
      : calm
        ? height * 0.62
        : wide
          ? height * 0.44
          : Math.min(height * 0.22, width * 0.44);
    const cx = disc ? disc.offsetLeft : width * (calm || !wide ? 0.5 : 0.75);
    const cy = disc ? disc.offsetTop : height * (calm ? 0.8 : wide ? 0.5 : 0.3);
    const at = (x: number, y: number): [number, number] => [cx + x * radius, cy - y * radius];
    const next = random(calm ? 11 : 3);

    // The air along the edge, where the page hasn't painted it.
    if (!disc) {
      const air = context.createRadialGradient(cx, cy, radius * 0.9, cx, cy, radius * 1.1);
      air.addColorStop(0, rgba(night["ink-muted"], 0));
      air.addColorStop(0.5, rgba(night["ink-muted"], 0.14));
      air.addColorStop(1, rgba(night["ink-muted"], 0));
      context.fillStyle = air;
      context.fillRect(cx - radius * 1.1, cy - radius * 1.1, radius * 2.2, radius * 2.2);
    }

    context.globalCompositeOperation = "lighter";
    for (const [index, light] of seen.entries()) {
      if (index % 16 === 0) {
        yield;
      }
      const [x, y] = at(light.at[0], light.at[1]);
      const dot = (0.5 + light.heat * 0.6) * Math.max(0.8, radius / 380);
      const edge = Math.min(1, light.at[2] / 0.35);
      context.fillStyle = rgba(night["ink-muted"], (0.22 + light.heat * 0.6) * edge * (calm ? 0.75 : 1));
      context.beginPath();
      context.arc(x, y, dot, 0, Math.PI * 2);
      context.fill();
    }

    // A few arcs, each from a city to a laptop it woke.
    const arcs = calm ? 6 : 12;
    for (let a = 0; a < arcs; a++) {
      yield;
      const city = cities[Math.floor(next() * cities.length)]!;
      const target = seen[Math.floor(next() * seen.length)]!.at;
      const [x0, y0] = at(city[0], city[1]);
      const [x1, y1] = at(target[0], target[1]);
      const lift = Math.hypot(x1 - x0, y1 - y0) * 0.35;
      const gradient = context.createLinearGradient(x0, y0, x1, y1);
      gradient.addColorStop(0, rgba(night.volt, 0));
      gradient.addColorStop(1, rgba(night.volt, calm ? 0.35 : 0.6));
      context.strokeStyle = gradient;
      context.lineWidth = 1;
      context.beginPath();
      context.moveTo(x0, y0);
      context.quadraticCurveTo((x0 + x1) / 2, (y0 + y1) / 2 - lift, x1, y1);
      context.stroke();
      const glow = radius * 0.045;
      const halo = context.createRadialGradient(x1, y1, 0, x1, y1, glow);
      halo.addColorStop(0, rgba(night.volt, 0.9));
      halo.addColorStop(0.15, rgba(night.volt, 0.35));
      halo.addColorStop(1, rgba(night.volt, 0));
      context.fillStyle = halo;
      context.fillRect(x1 - glow, y1 - glow, glow * 2, glow * 2);
    }
  }

  let latest = 0;
  async function draw(): Promise<void> {
    const mine = ++latest;
    const page = document.createElement("canvas");
    const context = page.getContext("2d");
    if (!context || !(await inSlices(paint(page, context), () => mine !== latest))) {
      return;
    }
    canvas.width = page.width;
    canvas.height = page.height;
    if (page.width > 0 && page.height > 0) {
      canvas.getContext("2d")?.drawImage(page, 0, 0);
    }
    host.setAttribute("data-ready", "");
  }

  // Drawn again only when the box's size changes: an observer's first call, as it starts, is the size being drawn.
  let size = "";
  const resize = new ResizeObserver(() => {
    const now = `${host.clientWidth}x${host.clientHeight}`;
    if (now !== size) {
      size = now;
      void draw();
    }
  });
  void inSlices(look(), () => latest < 0).then((looked) => {
    if (looked) {
      resize.observe(host);
    }
  });
  return {
    stop() {
      latest = Number.NEGATIVE_INFINITY;
      resize.disconnect();
      canvas.remove();
    },
  };
}
