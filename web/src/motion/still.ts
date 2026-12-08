import { themes } from "@/design/tokens";
import { random, type FieldMode } from "./india";
import { direction, WORLD_CITIES, worldLights } from "./world";

/**
 * The light field's still frame (web/DESIGN.md "Marketing expression"): Earth at night drawn once on a 2D canvas, a few
 * laptops awake in volt and the arcs that woke them, for reduced motion, a weak GPU or none. It never moves; it is drawn
 * again only when its box changes size.
 */
const night = themes.dark;

/** A colour token with an alpha, for the canvas: the token's six hex digits and two more. */
const rgba = (token: string, alpha: number): string =>
  `${token}${Math.round(Math.min(1, Math.max(0, alpha)) * 255)
    .toString(16)
    .padStart(2, "0")}`;

export function drawStill(host: HTMLElement, mode: FieldMode): { stop: () => void } {
  const calm = mode === "calm";
  const canvas = document.createElement("canvas");
  canvas.setAttribute("aria-hidden", "true");
  host.appendChild(canvas);
  const context = canvas.getContext("2d");
  // Asia, Africa and Europe in view.
  const face = [62, 18] as const;
  const seen = worldLights(0.4)
    .map((light) => ({ heat: light.heat, at: direction(light.lon, light.lat, face) }))
    .filter((light) => light.at[2] > 0.08);
  const cities = WORLD_CITIES.map(([lon, lat]) => direction(lon, lat, face)).filter((city) => city[2] > 0.3);

  function draw(): void {
    if (!context) {
      return;
    }
    const ratio = Math.min(window.devicePixelRatio || 1, 2);
    const width = host.clientWidth;
    const height = host.clientHeight;
    canvas.width = Math.round(width * ratio);
    canvas.height = Math.round(height * ratio);
    context.setTransform(ratio, 0, 0, ratio, 0, 0);
    context.clearRect(0, 0, width, height);
    const wide = width / height > 1.15;
    const radius = height * (calm ? 0.62 : wide ? 0.46 : 0.4);
    const cx = calm ? width / 2 : wide ? width * 0.72 : width / 2;
    const cy = height * (calm ? 0.8 : wide ? 0.5 : 0.6);
    const at = (x: number, y: number): [number, number] => [cx + x * radius, cy - y * radius];
    const next = random(calm ? 11 : 3);

    // The air along the edge.
    const air = context.createRadialGradient(cx, cy, radius * 0.9, cx, cy, radius * 1.07);
    air.addColorStop(0, rgba(night["ink-muted"], 0));
    air.addColorStop(0.58, rgba(night["ink-muted"], calm ? 0.12 : 0.18));
    air.addColorStop(1, rgba(night["ink-muted"], 0));
    context.fillStyle = air;
    context.fillRect(cx - radius * 1.1, cy - radius * 1.1, radius * 2.2, radius * 2.2);

    context.globalCompositeOperation = "lighter";
    for (const light of seen) {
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
    context.globalCompositeOperation = "source-over";
  }

  draw();
  // Drawn again only when the box's size changes: an observer's first call, as it starts, is the size just drawn.
  let size = `${host.clientWidth}x${host.clientHeight}`;
  let pending = 0;
  const resize = new ResizeObserver(() => {
    const now = `${host.clientWidth}x${host.clientHeight}`;
    if (now === size) {
      return;
    }
    size = now;
    cancelAnimationFrame(pending);
    pending = requestAnimationFrame(draw);
  });
  resize.observe(host);
  requestAnimationFrame(() => host.setAttribute("data-ready", ""));
  return {
    stop() {
      resize.disconnect();
      canvas.remove();
    },
  };
}
