import { OUTLINE } from "./outline";

/**
 * The light field's map (web/DESIGN.md "Marketing expression"): India's official outline, as the Survey of India draws it
 * (the whole of Jammu and Kashmir and Ladakh included), from Natural Earth's India point of view (src/motion/outline.ts,
 * ADR 0063), and the cities renters book from. It is art, not data: no point stands for a real laptop, and the page says
 * so under the hero.
 */

/** The hero's field, or the closing band's calm one. */
export type FieldMode = "hero" | "calm";

/** Where renters book from, and the weight of the laptops around each: [longitude, latitude, weight]. */
export const CITIES: ReadonlyArray<readonly [number, number, number]> = [
  [77.2, 28.6, 1], // Delhi
  [72.88, 19.08, 1], // Mumbai
  [77.59, 12.97, 1], // Bengaluru
  [78.49, 17.39, 0.9], // Hyderabad
  [80.27, 13.08, 0.8], // Chennai
  [88.36, 22.57, 0.8], // Kolkata
  [73.86, 18.52, 0.8], // Pune
  [72.57, 23.02, 0.7], // Ahmedabad
  [75.79, 26.91, 0.5], // Jaipur
  [80.95, 26.85, 0.5], // Lucknow
  [76.27, 9.93, 0.5], // Kochi
  [85.82, 20.3, 0.4], // Bhubaneswar
  [75.86, 22.72, 0.4], // Indore
  [76.78, 30.73, 0.4], // Chandigarh
  [91.74, 26.14, 0.35], // Guwahati
  [76.96, 11.0, 0.4], // Coimbatore
  [79.09, 21.15, 0.4], // Nagpur
  [83.3, 17.69, 0.35], // Visakhapatnam
  [85.14, 25.6, 0.35], // Patna
  [77.41, 23.26, 0.35], // Bhopal
];

/** The map's centre and the scale that makes a degree of longitude as long as one of latitude there. */
const CENTRE = [82.6, 22.6] as const;
const COS = Math.cos((CENTRE[1] * Math.PI) / 180);

/** A longitude and latitude on the map's plane: x east and y north, about -14 to 14 across. */
export function project(lon: number, lat: number): [number, number] {
  return [(lon - CENTRE[0]) * COS, lat - CENTRE[1]];
}

/** The outline's rings on the plane: the mainland first, then the islands. */
export const RINGS: ReadonlyArray<ReadonlyArray<readonly [number, number]>> = OUTLINE.map((flat) => {
  const ring: [number, number][] = [];
  for (let i = 0; i < flat.length; i += 2) {
    ring.push(project(flat[i]!, flat[i + 1]!));
  }
  return ring;
});

/**
 * Every ring's edges sorted into horizontal bands, so a point is tested only against the few edges that cross its height
 * rather than all of them: the same test, with the same answer, many times faster.
 */
const EDGE_LIST = RINGS.flatMap((ring) =>
  ring.map((point, i) => {
    const previous = ring[(i + ring.length - 1) % ring.length]!;
    return [point[0], point[1], previous[0], previous[1]] as const;
  }),
);
const BANDS = 128;
const LOW = Math.min(...EDGE_LIST.map((edge) => Math.min(edge[1], edge[3])));
const HIGH = Math.max(...EDGE_LIST.map((edge) => Math.max(edge[1], edge[3])));
const band = (y: number) => Math.min(BANDS - 1, Math.max(0, Math.floor(((y - LOW) / (HIGH - LOW)) * BANDS)));
const EDGES: (typeof EDGE_LIST)[] = Array.from({ length: BANDS }, () => []);
for (const edge of EDGE_LIST) {
  for (let k = band(Math.min(edge[1], edge[3])); k <= band(Math.max(edge[1], edge[3])); k++) {
    EDGES[k]!.push(edge);
  }
}

/** Whether a point is inside the outline (even-odd, by a ray to the east). */
export function inside(x: number, y: number): boolean {
  if (y < LOW || y >= HIGH) {
    return false;
  }
  let hit = false;
  for (const [xi, yi, xj, yj] of EDGES[band(y)]!) {
    if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) {
      hit = !hit;
    }
  }
  return hit;
}

/** The outline traced in points `step` apart: the coastline and the borders, lit. */
export function coast(step: number): number[] {
  const points: number[] = [];
  for (const ring of RINGS) {
    for (let i = 0; i < ring.length; i++) {
      const [x0, y0] = ring[i]!;
      const [x1, y1] = ring[(i + 1) % ring.length]!;
      const steps = Math.max(1, Math.round(Math.hypot(x1 - x0, y1 - y0) / step));
      for (let s = 0; s < steps; s++) {
        points.push(x0 + ((x1 - x0) * s) / steps, y0 + ((y1 - y0) * s) / steps);
      }
    }
  }
  return points;
}

/** A small, seeded random source, so every visit and the still frame draw the same map. */
export function random(seed: number): () => number {
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let t = state;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export interface Field {
  /** x, y, z per point; z is a little depth so the map has a body when it tilts. */
  positions: Float32Array;
  /** 0 to 1 per point: how near a city it is, which makes it brighter and likelier to wake. */
  heat: Float32Array;
  /** 0 to 1 per point, for twinkling out of step. */
  seeds: Float32Array;
  count: number;
  /** The cities on the plane, for the arcs' ends. */
  cities: Array<[number, number]>;
}

/**
 * The points: a jittered grid inside the outline, `spacing` apart (in the plane's units, about a degree), and more of
 * them around the cities. About 5,000 at 0.3, 2,500 at 0.42.
 */
export function field(spacing: number): Field {
  const next = random(7);
  const cities = CITIES.map(([lon, lat]) => project(lon, lat));
  const positions: number[] = [];
  const heat: number[] = [];
  const seeds: number[] = [];
  const warmth = (x: number, y: number) =>
    CITIES.reduce((sum, city, index) => {
      const [cx, cy] = cities[index]!;
      const d2 = (x - cx) ** 2 + (y - cy) ** 2;
      return sum + city[2] * Math.exp(-d2 / 1.6);
    }, 0);
  const push = (x: number, y: number) => {
    const warm = Math.min(1, warmth(x, y));
    positions.push(x, y, (next() - 0.5) * 0.35);
    heat.push(warm);
    seeds.push(next());
  };
  for (let y = -15; y <= 15; y += spacing * 0.866) {
    const row = Math.round(y / spacing);
    for (let x = -15; x <= 15; x += spacing) {
      const px = x + (row % 2 ? spacing / 2 : 0) + (next() - 0.5) * spacing * 0.5;
      const py = y + (next() - 0.5) * spacing * 0.5;
      if (inside(px, py)) {
        push(px, py);
      }
    }
  }
  // The cities' own clusters: laptops are where people are.
  CITIES.forEach((city, index) => {
    const [cx, cy] = cities[index]!;
    const extra = Math.round((city[2] * 60 * 0.3) / spacing);
    for (let i = 0; i < extra; i++) {
      const angle = next() * Math.PI * 2;
      const radius = Math.sqrt(-2 * Math.log(1 - next() * 0.98)) * 0.45;
      const px = cx + Math.cos(angle) * radius;
      const py = cy + Math.sin(angle) * radius;
      if (inside(px, py)) {
        push(px, py);
      }
    }
  });
  return {
    positions: Float32Array.from(positions),
    heat: Float32Array.from(heat),
    seeds: Float32Array.from(seeds),
    count: heat.length,
    cities,
  };
}
