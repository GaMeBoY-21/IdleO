/**
 * The light field's map (web/DESIGN.md "Marketing expression"): India's outline as the Survey of India draws it, the whole
 * of Jammu and Kashmir and Ladakh included, simplified to about a hundred points, and the cities renters book from. It is
 * art, not data: no point stands for a real laptop, and the page says so under the hero.
 */

/** The hero's field, or the closing band's calm one. */
export type FieldMode = "hero" | "calm";

/** [longitude, latitude], clockwise from the Rann of Kutch. */
const OUTLINE: ReadonlyArray<readonly [number, number]> = [
  [68.4, 23.6],
  [69.6, 24.3],
  [71.0, 24.4],
  [70.6, 25.6],
  [70.1, 26.5],
  [69.6, 27.1],
  [70.5, 28.0],
  [71.9, 27.9],
  [72.5, 28.9],
  [73.4, 29.9],
  [74.0, 30.4],
  [74.6, 31.0],
  [74.6, 31.7],
  [75.2, 32.3],
  [74.6, 32.8],
  [73.7, 33.0],
  [73.6, 33.8],
  [73.4, 34.5],
  [73.9, 35.2],
  [72.6, 35.9],
  [72.9, 36.7],
  [74.0, 36.9],
  [74.9, 37.1],
  [75.8, 36.6],
  [76.9, 35.9],
  [77.8, 35.5],
  [79.0, 35.6],
  [80.3, 35.4],
  [80.2, 34.6],
  [79.2, 34.2],
  [78.9, 33.3],
  [79.4, 32.5],
  [78.7, 32.0],
  [78.8, 31.3],
  [79.8, 30.9],
  [80.9, 30.2],
  [80.5, 29.6],
  [80.1, 28.8],
  [81.2, 28.3],
  [82.0, 27.9],
  [83.3, 27.4],
  [84.1, 27.5],
  [84.6, 27.0],
  [85.2, 26.75],
  [86.0, 26.6],
  [87.0, 26.4],
  [88.05, 26.45],
  [88.0, 27.1],
  [88.1, 27.9],
  [88.8, 28.1],
  [88.9, 27.5],
  [88.75, 27.1],
  [89.7, 26.75],
  [90.6, 26.8],
  [91.6, 26.8],
  [92.1, 26.9],
  [91.9, 27.7],
  [92.6, 28.0],
  [93.4, 28.7],
  [94.4, 29.3],
  [95.4, 29.2],
  [96.1, 29.4],
  [96.9, 28.6],
  [97.4, 28.2],
  [97.1, 27.6],
  [96.2, 27.3],
  [95.5, 26.8],
  [95.1, 26.0],
  [94.7, 25.4],
  [94.3, 24.4],
  [93.6, 24.0],
  [93.4, 23.3],
  [93.4, 22.6],
  [92.9, 22.0],
  [92.6, 21.95],
  [92.3, 22.6],
  [92.25, 23.6],
  [92.0, 23.4],
  [91.75, 22.95],
  [91.35, 23.25],
  [91.2, 23.8],
  [91.6, 24.15],
  [92.05, 24.4],
  [92.4, 24.95],
  [91.5, 25.15],
  [90.4, 25.2],
  [89.85, 25.3],
  [89.85, 25.95],
  [89.0, 26.2],
  [88.45, 26.35],
  [88.2, 25.8],
  [88.05, 25.3],
  [88.45, 24.8],
  [88.75, 24.2],
  [88.95, 23.2],
  [89.05, 22.1],
  [88.95, 21.6],
  [88.2, 21.6],
  [87.5, 21.5],
  [86.8, 20.6],
  [85.4, 19.6],
  [84.2, 18.4],
  [83.2, 17.6],
  [82.2, 16.6],
  [81.2, 15.8],
  [80.3, 15.5],
  [80.1, 14.0],
  [80.3, 13.1],
  [79.9, 11.8],
  [79.8, 10.3],
  [79.3, 9.3],
  [77.55, 8.08],
  [76.6, 8.9],
  [76.2, 10.0],
  [75.8, 11.3],
  [75.0, 12.8],
  [74.6, 14.0],
  [73.8, 15.4],
  [73.2, 17.0],
  [72.8, 19.0],
  [72.7, 20.5],
  [72.6, 21.2],
  [72.5, 22.2],
  [72.1, 21.3],
  [71.0, 20.8],
  [70.0, 21.5],
  [69.0, 22.3],
  [69.7, 22.8],
  [70.3, 22.9],
  [69.2, 23.0],
];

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

const POLYGON = OUTLINE.map(([lon, lat]) => project(lon, lat));

/**
 * The outline's edges sorted into horizontal bands, so a point is tested only against the few edges that cross its
 * height rather than all of them: the same test, with the same answer, several times faster (it ran long enough on a
 * slow phone to hold up the page).
 */
const BANDS = 64;
const LOW = Math.min(...POLYGON.map(([, y]) => y));
const HIGH = Math.max(...POLYGON.map(([, y]) => y));
const band = (y: number) => Math.min(BANDS - 1, Math.floor(((y - LOW) / (HIGH - LOW)) * BANDS));
const EDGES: number[][] = Array.from({ length: BANDS }, () => []);
POLYGON.forEach(([, yi], i) => {
  const yj = POLYGON[(i + POLYGON.length - 1) % POLYGON.length]![1];
  for (let k = band(Math.min(yi, yj)); k <= band(Math.max(yi, yj)); k++) {
    EDGES[k]!.push(i);
  }
});

/** Whether a point is inside the outline (even-odd, by a ray to the east). */
function inside(x: number, y: number): boolean {
  if (y < LOW || y >= HIGH) {
    return false;
  }
  let hit = false;
  for (const i of EDGES[band(y)]!) {
    const [xi, yi] = POLYGON[i]!;
    const [xj, yj] = POLYGON[(i + POLYGON.length - 1) % POLYGON.length]!;
    if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) {
      hit = !hit;
    }
  }
  return hit;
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
