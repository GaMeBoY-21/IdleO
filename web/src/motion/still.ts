import { themes } from "@/design/tokens";
import { field, random, type FieldMode } from "./india";

/**
 * The light field's still frame (web/DESIGN.md "Marketing expression"): the same map drawn once on a 2D canvas, a few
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
  const map = field(0.34);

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
    // The plane's units to pixels: the map a little taller than wide, as the field's tilt draws it.
    const scale = (height * (calm ? 0.95 : wide ? 0.9 : 0.8)) / 29;
    const cx = calm ? width / 2 : wide ? width * 0.72 : width / 2;
    const cy = height * (calm ? 0.55 : 0.5);
    const squash = 0.86;
    const at = (x: number, y: number): [number, number] => [cx + x * scale, cy - y * scale * squash];
    const next = random(calm ? 11 : 3);

    context.globalCompositeOperation = "lighter";
    for (let i = 0; i < map.count; i++) {
      const [x, y] = at(map.positions[i * 3]!, map.positions[i * 3 + 1]!);
      const heat = map.heat[i]!;
      const radius = (0.9 + heat * 0.8) * (scale / 24);
      // Where lights crowd, each gives its share, so a city's core is as bright as its size says, never a white blob.
      const share = 1 / Math.max(1, (map.crowd[i]! * Math.PI * radius * radius) / (scale * scale * squash));
      const light = (0.45 + heat * 0.5 + map.seeds[i]! * 0.2) * share * (calm ? 0.75 : 1);
      context.fillStyle = rgba(night["ink-muted"], light);
      context.beginPath();
      context.arc(x, y, radius, 0, Math.PI * 2);
      context.fill();
    }

    // A few arcs, each from a city to a laptop it woke.
    const arcs = calm ? 6 : 12;
    for (let a = 0; a < arcs; a++) {
      const city = map.cities[Math.floor(next() * map.cities.length)]!;
      const target = Math.floor(next() * map.count);
      const [x0, y0] = at(city[0], city[1]);
      const [x1, y1] = at(map.positions[target * 3]!, map.positions[target * 3 + 1]!);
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
      const halo = context.createRadialGradient(x1, y1, 0, x1, y1, scale * 0.5);
      halo.addColorStop(0, rgba(night.volt, 0.9));
      halo.addColorStop(0.15, rgba(night.volt, 0.35));
      halo.addColorStop(1, rgba(night.volt, 0));
      context.fillStyle = halo;
      context.fillRect(x1 - scale * 0.5, y1 - scale * 0.5, scale, scale);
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
