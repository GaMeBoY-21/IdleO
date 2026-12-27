import { themes } from "@/design/tokens";
import { arc, cities, lights, random, turned } from "./world";

/**
 * The planet's still frame (ADR 0086): the same lights and a few arcs, drawn once on a 2D canvas over the disc the page
 * paints, for reduced motion, a weak GPU or none. It never moves, and is drawn again only when its box changes size. It's
 * drawn a few milliseconds at a time, out of sight, and shown once it's all there: the page answers a tap all along.
 */
const SLICE_MS = 4;
const WIDE = 1.2;
const night = themes.dark;

/** A colour token with an alpha, for the canvas: the token's six hex digits and two more. */
const rgba = (token: string, alpha: number): string =>
  `${token}${Math.round(Math.min(1, Math.max(0, alpha)) * 255)
    .toString(16)
    .padStart(2, "0")}`;

function* paint(page: HTMLCanvasElement, size: number): Generator<void> {
  const context = page.getContext("2d");
  if (!context) {
    return;
  }
  const ratio = Math.min(devicePixelRatio || 1, 1.5);
  const side = size * WIDE;
  page.width = page.height = Math.round(side * ratio);
  context.scale(ratio, ratio);
  const at = (x: number, y: number) => [side / 2 + (x * size) / 2, side / 2 - (y * size) / 2] as const;
  const world = lights();
  yield;
  const bright = Math.max(0.8, size / 560);
  for (let index = 0; index < world.length; index += 4) {
    if (index % 64 === 0) {
      yield;
    }
    const heat = world[index + 3]!;
    const [x, y, z] = turned(world.subarray(index, index + 3), 0);
    if (z > 0.03) {
      const [px, py] = at(x, y);
      context.fillStyle = rgba(
        heat > 0.55 ? night.ink : night["ink-muted"],
        (0.24 + heat * 0.8) * Math.min(1, z / 0.35) * (x > 0.6 ? 0.6 : 1),
      );
      context.beginPath();
      context.arc(px, py, (0.5 + heat * 1.05) * bright, 0, Math.PI * 2);
      context.fill();
    }
  }
  const next = random(5);
  const near = cities.filter((city) => turned(city, 0)[2] > 0.4);
  for (let count = 0; count < 7; count++) {
    yield;
    const from = near[Math.floor(next() * near.length)]!;
    const pick = Math.floor((next() * world.length) / 4) * 4;
    const to = [...world.subarray(pick, pick + 3)];
    if (turned(to, 0)[2] < 0.35) {
      continue;
    }
    const line = arc(from, to, 24).map((point) => {
      const [x, y] = turned(point, 0);
      return at(x, y);
    });
    const end = line.at(-1)!;
    const fade = context.createLinearGradient(...line[0]!, ...end);
    fade.addColorStop(0, rgba(night.volt, 0.05));
    fade.addColorStop(1, rgba(night.volt, 0.7));
    context.strokeStyle = fade;
    context.beginPath();
    line.forEach(([x, y]) => context.lineTo(x, y));
    context.stroke();
    const glow = context.createRadialGradient(...end, 0, ...end, 8 * bright);
    glow.addColorStop(0, rgba(night.volt, 0.9));
    glow.addColorStop(1, rgba(night.volt, 0));
    context.fillStyle = glow;
    context.fillRect(end[0] - 10, end[1] - 10, 20, 20);
  }
}

export function drawStill(host: HTMLElement): void {
  let drawn = 0;
  const draw = async () => {
    const size = (drawn = host.clientWidth);
    const page = document.createElement("canvas");
    const steps = paint(page, size);
    for (let done = false; !done;) {
      const until = performance.now() + SLICE_MS;
      do {
        done = steps.next().done ?? false;
      } while (!done && performance.now() < until);
      await new Promise((resolve) => setTimeout(resolve, 0));
      if (size !== drawn) {
        return;
      }
    }
    host.querySelector("canvas")?.remove();
    host.append(page);
    host.setAttribute("data-ready", "still");
  };
  new ResizeObserver(() => {
    if (host.clientWidth && host.clientWidth !== drawn) {
      void draw();
    }
  }).observe(host);
}
