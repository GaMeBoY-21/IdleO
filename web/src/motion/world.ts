import { WORLD, WORLD_FIRST } from "./world.gen";

/**
 * Earth at night (web/DESIGN.md "The website", ADR 0086): a light where the world's people live (GeoNames,
 * src/motion/world.gen.ts), as a direction from the planet's centre. No border is drawn. It is art, not data: no point
 * stands for a real laptop, and the page says so under it.
 */

const RAD = Math.PI / 180;
/** The point of the Earth in front as the page opens: India, with Asia, Africa and Europe in view. */
const FACE = [70, 20] as const;
/** The planet's axis, tipped toward the reader as `FACE` is: what it turns about. */
export const TIP = FACE[1] * RAD;

/** A longitude and latitude as a direction before the tip: x east, y along the axis, z toward the reader. */
function direction(lon: number, lat: number): [number, number, number] {
  const turn = (lon - FACE[0]) * RAD;
  return [Math.cos(lat * RAD) * Math.sin(turn), Math.sin(lat * RAD), Math.cos(lat * RAD) * Math.cos(turn)];
}

/** The same direction once the planet has turned by `angle` and is tipped: x right, y up, z out of the page. */
export function turned(
  [x, y, z]: ArrayLike<number> & Iterable<number>,
  angle: number,
): [number, number, number] {
  const east = x! * Math.cos(angle) + z! * Math.sin(angle);
  const near = z! * Math.cos(angle) - x! * Math.sin(angle);
  return [east, y! * Math.cos(TIP) - near * Math.sin(TIP), y! * Math.sin(TIP) + near * Math.cos(TIP)];
}

/** Cities the arcs, renters' jobs, start in: [longitude, latitude]. */
const CITIES = [
  [77.59, 12.97], // Bengaluru
  [72.88, 19.08], // Mumbai
  [77.2, 28.6], // Delhi
  [103.82, 1.35], // Singapore
  [139.69, 35.69], // Tokyo
  [151.21, -33.87], // Sydney
  [55.27, 25.2], // Dubai
  [13.4, 52.52], // Berlin
  [-0.13, 51.51], // London
  [31.24, 30.04], // Cairo
  [3.38, 6.52], // Lagos
  [36.82, -1.29], // Nairobi
  [28.05, -26.2], // Johannesburg
  [-46.63, -23.55], // Sao Paulo
  [-99.13, 19.43], // Mexico City
  [-74.01, 40.71], // New York
  [-122.42, 37.77], // San Francisco
] as const;
export const cities = CITIES.map(([lon, lat]) => direction(lon, lat));

/** The world's lights, four numbers each: the direction, and how bright, 0 to 1. A village is dim, a great city brightest. */
export function lights(): Float32Array {
  const read = (at: number) => {
    const code = WORLD.charCodeAt(at);
    return (code > 92 ? code - 1 : code) - 36;
  };
  const all = new Float32Array(WORLD.length);
  let lat = WORLD_FIRST;
  for (let at = 0; at < WORLD.length; at += 4) {
    lat += read(at);
    all.set(direction((read(at + 1) * 90 + read(at + 2)) / 5 - 180, lat / 5), at);
    all[at + 3] = Math.min(1, read(at + 3) / 27);
  }
  return all;
}

/** A small seeded stream of numbers from 0 to 1: the same planet every visit. */
export function random(seed: number): () => number {
  let state = seed;
  return () => {
    state = (state * 48271) % 2147483647;
    return state / 2147483647;
  };
}

/** The points of an arc from one direction to another, rising off the ground at its middle. */
export function arc(from: number[], to: number[], steps: number): number[][] {
  const apart = Math.acos(
    Math.max(
      -1,
      Math.min(
        1,
        from.reduce((sum, part, i) => sum + part * to[i]!, 0),
      ),
    ),
  );
  return Array.from({ length: steps }, (_, step) => {
    const t = step / (steps - 1);
    const lift = (1 + 0.32 * apart * t * (1 - t) * 2) / (Math.sin(apart) || 1);
    return from.map((part, i) => (part * Math.sin((1 - t) * apart) + to[i]! * Math.sin(t * apart)) * lift);
  });
}
