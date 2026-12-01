import { OUTLINE } from "./outline";
import { PLACES, PLACES_LEAST, PLACES_STEP } from "./places.gen";

/**
 * The light field's map (web/DESIGN.md "Marketing expression"): India's official outline, as the Survey of India draws it
 * (the whole of Jammu and Kashmir and Ladakh included), from Natural Earth's India point of view (src/motion/outline.ts,
 * ADR 0063); its lights, spread as India's people are (GeoNames, src/motion/places.gen.ts); and the cities renters book
 * from. It is art, not data: no point stands for a real laptop, and the page says so under the hero.
 */

/** The hero's field, or the closing band's calm one. */
export type FieldMode = "hero" | "calm";

/** Where renters book from, for the arcs that carry their jobs: [longitude, latitude, weight]. */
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

/** Every place of PLACES_LEAST people or more on the plane: [x, y, people]. */
export const PEOPLE: ReadonlyArray<readonly [number, number, number]> = (() => {
  const people: [number, number, number][] = [];
  let lon = 0;
  let lat = 0;
  for (let i = 0; i < PLACES.length; i += 3) {
    lon += PLACES[i]!;
    lat += PLACES[i + 1]!;
    people.push([...project(lon * PLACES_STEP, lat * PLACES_STEP), PLACES_LEAST * 2 ** (PLACES[i + 2]! / 4)]);
  }
  return people;
})();

/** The country's extent on the plane, for the grids below. */
const EDGE = 16;

/**
 * How peopled the land is around a point, 0 to 1: the places' people summed into half-unit cells and blurred, so the
 * Gangetic plain is lit, the Thar and the high Himalaya dark.
 */
const peopled = (() => {
  const CELL = 0.5;
  const N = Math.ceil((EDGE * 2) / CELL);
  let grid = new Float32Array(N * N);
  for (const [x, y, people] of PEOPLE) {
    const i = Math.floor((x + EDGE) / CELL);
    const j = Math.floor((y + EDGE) / CELL);
    if (i >= 0 && i < N && j >= 0 && j < N) {
      grid[j * N + i]! += people;
    }
  }
  for (let pass = 0; pass < 2; pass++) {
    const blurred = new Float32Array(N * N);
    for (let j = 0; j < N; j++) {
      for (let i = 0; i < N; i++) {
        let sum = 0;
        let weight = 0;
        for (let dj = -1; dj <= 1; dj++) {
          for (let di = -1; di <= 1; di++) {
            const w = (2 - Math.abs(di)) * (2 - Math.abs(dj));
            const ii = i + di;
            const jj = j + dj;
            if (ii >= 0 && ii < N && jj >= 0 && jj < N) {
              sum += grid[jj * N + ii]! * w;
              weight += w;
            }
          }
        }
        blurred[j * N + i] = sum / weight;
      }
    }
    grid = blurred;
  }
  return (x: number, y: number): number => {
    const i = Math.min(N - 1, Math.max(0, Math.floor((x + EDGE) / CELL)));
    const j = Math.min(N - 1, Math.max(0, Math.floor((y + EDGE) / CELL)));
    return 1 - Math.exp(-grid[j * N + i]! / 400_000);
  };
})();

/** How bright a place's lights are, 0 to 1, by its people: a village of 1,000 dim, a city of 12 million or more brightest. */
export const brightness = (people: number): number => Math.min(1, Math.log10(people / 1000) / 4.1);

/** One light: where it is, and how bright, 0 to 1 (a village's dim, a big city's core bright). */
export interface Light {
  x: number;
  y: number;
  heat: number;
}

/**
 * India's lights: a jittered grid `spacing` apart (in the plane's units, about a degree), thinned and dimmed where few
 * people live, and one more light for every `perLight` people in a place, spread over a city's breadth (wider for a
 * bigger one) and brighter toward its core. A place smaller than `perLight` is lit by chance in proportion.
 */
export function lights(spacing: number, perLight: number, next: () => number): Light[] {
  const out: Light[] = [];
  for (let y = -EDGE; y <= EDGE; y += spacing * 0.866) {
    const row = Math.round(y / spacing);
    for (let x = -EDGE; x <= EDGE; x += spacing) {
      const px = x + (row % 2 ? spacing / 2 : 0) + (next() - 0.5) * spacing * 0.7;
      const py = y + (next() - 0.5) * spacing * 0.7;
      const life = peopled(px, py);
      if (next() < 0.2 + 0.8 * life && inside(px, py)) {
        out.push({ x: px, y: py, heat: 0.15 * life });
      }
    }
  }
  for (const [cx, cy, people] of PEOPLE) {
    const count = Math.floor(people / perLight + next());
    // About a city's breadth: Mumbai's lights spread some 30 km, a town's a kilometre or two.
    const sigma = 0.0009 * Math.sqrt(people / 1000) + 0.004;
    const size = brightness(people);
    for (let i = 0; i < count; i++) {
      const angle = next() * Math.PI * 2;
      const r2 = -2 * Math.log(1 - next() * 0.99);
      const px = cx + Math.cos(angle) * Math.sqrt(r2) * sigma;
      const py = cy + Math.sin(angle) * Math.sqrt(r2) * sigma;
      if (inside(px, py)) {
        out.push({ x: px, y: py, heat: size * (0.55 + 0.45 * Math.exp(-r2 / 2)) });
      }
    }
  }
  return out;
}

/**
 * How many lights crowd around each, per square unit of the plane, from a count in small cells: where they crowd, the
 * field gives each a share of the light, so a city's core is as bright as its size says and never a clipped white blob.
 */
export function crowding(positions: ArrayLike<number>, stride: number): Float32Array {
  const CELL = 0.04;
  const N = Math.ceil((EDGE * 2) / CELL);
  const count = Math.floor(positions.length / stride);
  const cells = new Uint16Array(N * N);
  const cellOf = (k: number) => {
    const i = Math.min(N - 1, Math.max(0, Math.floor((positions[k * stride]! + EDGE) / CELL)));
    const j = Math.min(N - 1, Math.max(0, Math.floor((positions[k * stride + 1]! + EDGE) / CELL)));
    return [i, j] as const;
  };
  for (let k = 0; k < count; k++) {
    const [i, j] = cellOf(k);
    cells[j * N + i] = Math.min(65535, cells[j * N + i]! + 1);
  }
  const crowd = new Float32Array(count);
  for (let k = 0; k < count; k++) {
    const [i, j] = cellOf(k);
    let sum = 0;
    for (let dj = -1; dj <= 1; dj++) {
      for (let di = -1; di <= 1; di++) {
        sum += cells[Math.min(N - 1, Math.max(0, j + dj)) * N + Math.min(N - 1, Math.max(0, i + di))]!;
      }
    }
    crowd[k] = sum / (9 * CELL * CELL);
  }
  return crowd;
}

export interface Field {
  /** x, y, z per point; z is a little depth so the map has a body when it tilts. */
  positions: Float32Array;
  /** 0 to 1 per point: how bright it is, a city's core brightest, which also makes it likelier to wake. */
  heat: Float32Array;
  /** 0 to 1 per point, for twinkling out of step. */
  seeds: Float32Array;
  /** How many lights crowd around each, per square unit of the plane ([crowding]). */
  crowd: Float32Array;
  count: number;
  /** The cities on the plane, for the arcs' ends. */
  cities: Array<[number, number]>;
}

/**
 * The points for the Rent and Earn pages' fields and the still frame: India's lights with the grid `spacing` apart (in
 * the plane's units, about a degree) and a light for every 500,000 people at 0.3, fewer as the spacing widens. About
 * 5,000 at 0.3, 3,000 at 0.44.
 */
export function field(spacing: number): Field {
  const next = random(7);
  const cities = CITIES.map(([lon, lat]) => project(lon, lat));
  const lit = lights(spacing, (500_000 * spacing) / 0.3, next);
  const positions = Float32Array.from(lit.flatMap(({ x, y }) => [x, y, (next() - 0.5) * 0.35]));
  return {
    positions,
    crowd: crowding(positions, 3),
    heat: Float32Array.from(lit, ({ heat }) => heat),
    seeds: Float32Array.from(lit, () => next()),
    count: lit.length,
    cities,
  };
}
