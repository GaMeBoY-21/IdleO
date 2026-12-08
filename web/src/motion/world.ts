import { random } from "./india";
import { WORLD, WORLD_LEAST, WORLD_STEP } from "./world.gen";

/**
 * Earth at night (web/DESIGN.md "Marketing expression", ADR 0066): lights where the world's people live (GeoNames,
 * src/motion/world.gen.ts) on a sphere that India's own map (src/motion/india.ts) lies on, so the home page's camera can fall
 * from the one into the other. It draws no borders. It is art, not data: no point stands for a real laptop, and the page
 * says so under the hero.
 */

/** The globe's radius in the India map's units, where one is about a degree: so both are the same scale. */
export const RADIUS = 180 / Math.PI;

/** The point of the Earth that faces the camera, at the India map's own centre. */
const FACE = [82.6, 22.6] as const;
const RAD = Math.PI / 180;

/** The Earth's axis in the scene, for turning the globe about. */
export const AXIS = [0, Math.cos(FACE[1] * RAD), Math.sin(FACE[1] * RAD)] as const;

/** A longitude and latitude as a direction from the Earth's centre: x east, y north and z toward the camera at `face`. */
export function direction(
  lon: number,
  lat: number,
  face: readonly [number, number] = FACE,
): [number, number, number] {
  const turn = (lon - face[0]) * RAD;
  const up = lat * RAD;
  const tip = face[1] * RAD;
  return [
    Math.cos(up) * Math.sin(turn),
    Math.cos(tip) * Math.sin(up) - Math.sin(tip) * Math.cos(up) * Math.cos(turn),
    Math.sin(tip) * Math.sin(up) + Math.cos(tip) * Math.cos(up) * Math.cos(turn),
  ];
}

/** Cities on every continent, where the arcs that carry renters' jobs start: [longitude, latitude]. */
export const WORLD_CITIES: ReadonlyArray<readonly [number, number]> = [
  [77.59, 12.97], // Bengaluru
  [72.88, 19.08], // Mumbai
  [77.2, 28.6], // Delhi
  [103.82, 1.35], // Singapore
  [106.83, -6.2], // Jakarta
  [139.69, 35.69], // Tokyo
  [126.98, 37.57], // Seoul
  [151.21, -33.87], // Sydney
  [55.27, 25.2], // Dubai
  [28.98, 41.01], // Istanbul
  [13.4, 52.52], // Berlin
  [2.35, 48.86], // Paris
  [-0.13, 51.51], // London
  [-3.7, 40.42], // Madrid
  [31.24, 30.04], // Cairo
  [3.38, 6.52], // Lagos
  [36.82, -1.29], // Nairobi
  [28.05, -26.2], // Johannesburg
  [-46.63, -23.55], // Sao Paulo
  [-58.38, -34.6], // Buenos Aires
  [-74.07, 4.71], // Bogota
  [-99.13, 19.43], // Mexico City
  [-74.01, 40.71], // New York
  [-79.38, 43.65], // Toronto
  [-87.63, 41.88], // Chicago
  [-122.42, 37.77], // San Francisco
];

export interface WorldLight {
  lon: number;
  lat: number;
  /** 0 to 1: a village's dim, a great city's core brightest. */
  heat: number;
}

/**
 * The world's lights: one for each place and more the more people live there, but ever fewer for each of them, as a photograph
 * from orbit shows it: a city of twenty million is brighter than one of two, not ten times as bright. Spread over the place's
 * breadth. `density` is 1 for the live globe; less draws fewer. The same every visit. One at a time, so whoever asks can stop for
 * breath between them.
 */
export function* worldLights(density: number): Generator<WorldLight> {
  const next = random(17);
  let lon = 0;
  let lat = 0;
  for (let i = 0; i < WORLD.length; i += 3) {
    lon += WORLD[i]!;
    lat += WORLD[i + 1]!;
    const people = WORLD_LEAST * 2 ** (WORLD[i + 2]! / 4);
    const heat = Math.min(1, Math.log10(people / WORLD_LEAST) / 3.4);
    const count = Math.max(1, Math.floor((people / 30_000) ** 0.72 * density + next()));
    const reach = 0.2 + 0.00014 * Math.sqrt(people);
    for (let n = 0; n < count; n++) {
      const angle = next() * Math.PI * 2;
      const far = Math.sqrt(-2 * Math.log(1 - next() * 0.97)) * reach;
      yield {
        lon: lon * WORLD_STEP + (Math.cos(angle) * far) / Math.max(0.2, Math.cos(lat * WORLD_STEP * RAD)),
        lat: lat * WORLD_STEP + Math.sin(angle) * far,
        heat: heat * (0.45 + 0.55 * Math.exp(-far / reach)),
      };
    }
  }
}
