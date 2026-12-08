import {
  AdditiveBlending,
  BackSide,
  BufferAttribute,
  BufferGeometry,
  Color,
  Group,
  LineSegments,
  Mesh,
  MeshBasicMaterial,
  Points,
  ShaderMaterial,
  SphereGeometry,
  Vector3,
  type Camera,
} from "three";
import { themes } from "@/design/tokens";
import { random } from "./india";
import { AXIS, direction, RADIUS, WORLD_CITIES, worldLights } from "./world";

/**
 * Earth at night in three.js (web/DESIGN.md "Marketing expression"): the world's lights, a thin rim of air, and jobs crossing
 * from a renter's city to a laptop that wakes in volt, on whichever side faces the camera. The home page's journey starts
 * and ends on it, and the Rent and Earn pages' fields are it alone.
 */
export interface Globe {
  group: Group;
  /** Turns it about its axis: 0 has India in front. */
  turn(angle: number): void;
  /** Sends a job from a city in view to a laptop in view. */
  send(clock: number): void;
  /** Once a frame: `shown` 0 to 1 is how much of it there is, and `scale` pixels per unit at a distance of one. */
  update(clock: number, shown: number, gain: number, scale: number, camera: Camera): void;
  dispose(): void;
}

const ARCS = 40;
const SEGMENTS = 48;
const FLIGHT = 1.7;

export function buildGlobe(lite: boolean, pixel: number): Globe {
  const night = themes.dark;
  const next = random(9);
  const group = new Group();
  // The India map's plane touches the sphere at its centre.
  group.position.z = -RADIUS;

  const lights = [...worldLights(lite ? 0.45 : 1)];
  const count = lights.length;
  const positions = new Float32Array(count * 3);
  const heat = new Float32Array(count);
  const seeds = new Float32Array(count);
  const wakeAt = new Float32Array(count).fill(-100);
  lights.forEach((light, i) => {
    const [x, y, z] = direction(light.lon, light.lat);
    positions.set([x * RADIUS, y * RADIUS, z * RADIUS], i * 3);
    heat[i] = light.heat;
    seeds[i] = next();
  });
  const uniforms = {
    uTime: { value: 0 },
    uPixel: { value: pixel },
    uScale: { value: 1 },
    uGain: { value: 0 },
    uIdle: { value: new Color(night["ink-subtle"]) },
    uWarm: { value: new Color(night.ink) },
    uVolt: { value: new Color(night.volt) },
  };
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new BufferAttribute(positions, 3));
  geometry.setAttribute("aHeat", new BufferAttribute(heat, 1));
  geometry.setAttribute("aSeed", new BufferAttribute(seeds, 1));
  const wakeAttribute = new BufferAttribute(wakeAt, 1);
  geometry.setAttribute("aWake", wakeAttribute);
  const points = new Points(
    geometry,
    new ShaderMaterial({
      transparent: true,
      depthWrite: false,
      blending: AdditiveBlending,
      uniforms,
      vertexShader: /* glsl */ `
        attribute float aHeat; attribute float aSeed; attribute float aWake;
        uniform float uTime; uniform float uPixel; uniform float uScale; uniform float uGain;
        varying float vLight; varying float vWake; varying float vHeat; varying float vCore;
        void main() {
          vec4 world = modelMatrix * vec4(position, 1.0);
          vec3 up = normalize(mat3(modelMatrix) * position);
          // Gone before the edge of the Earth, as city lights are through that much air.
          float facing = smoothstep(0.02, 0.35, dot(up, normalize(cameraPosition - world.xyz)));
          float age = uTime - aWake;
          vWake = age >= 0.0 ? exp(-age / 5.0) : 0.0;
          float twinkle = 0.85 + 0.15 * sin(uTime * (0.4 + aSeed) + aSeed * 40.0);
          vHeat = aHeat;
          vLight = (0.3 + aHeat * 0.5) * twinkle * facing * uGain;
          vec4 mv = viewMatrix * world;
          gl_Position = projectionMatrix * mv;
          float size = clamp(0.32 * uScale / -mv.z, 1.2 * uPixel, 5.0 * uPixel) * (0.7 + aHeat * 0.6);
          float grow = 1.0 + vWake * 7.0;
          vCore = 1.0 / grow;
          vWake *= facing * uGain;
          gl_PointSize = facing > 0.0 ? size * grow : 0.0;
        }`,
      fragmentShader: /* glsl */ `
        uniform vec3 uIdle; uniform vec3 uWarm; uniform vec3 uVolt;
        varying float vLight; varying float vWake; varying float vHeat; varying float vCore;
        void main() {
          float r = length(gl_PointCoord - 0.5) * 2.0;
          float core = 1.0 - smoothstep(vCore * 0.55, vCore, r);
          float halo = exp(-r * r * 6.0) * vWake * 0.75;
          vec3 colour = mix(mix(uIdle, uWarm, vHeat), uVolt, clamp(vWake * 2.0, 0.0, 1.0));
          float a = core * clamp(vLight + vWake, 0.0, 1.0) + halo;
          gl_FragColor = vec4(colour * a, a);
        }`,
    }),
  );

  // The Earth itself, seen only by what it hides: the far side's arcs.
  const body = new Mesh(
    new SphereGeometry(RADIUS * 0.995, 64, 48),
    new MeshBasicMaterial({ colorWrite: false }),
  );
  body.renderOrder = -10;
  // The air, lit along the edge.
  const air = new Mesh(
    new SphereGeometry(RADIUS * 1.045, 64, 48),
    new ShaderMaterial({
      transparent: true,
      depthWrite: false,
      side: BackSide,
      blending: AdditiveBlending,
      uniforms: { uGain: uniforms.uGain, uAir: { value: new Color(night["ink-muted"]) } },
      vertexShader: /* glsl */ `
        varying vec3 vNormal; varying vec3 vView;
        void main() {
          vec4 world = modelMatrix * vec4(position, 1.0);
          vNormal = normalize(mat3(modelMatrix) * position);
          vView = normalize(cameraPosition - world.xyz);
          gl_Position = projectionMatrix * viewMatrix * world;
        }`,
      fragmentShader: /* glsl */ `
        uniform vec3 uAir; uniform float uGain; varying vec3 vNormal; varying vec3 vView;
        void main() {
          float edge = max(0.0, -dot(normalize(vNormal), normalize(vView)));
          float a = pow(clamp(edge / 0.3, 0.0, 1.0), 2.5) * 0.4 * uGain;
          gl_FragColor = vec4(uAir * a, a);
        }`,
    }),
  );

  const arcPositions = new Float32Array(ARCS * SEGMENTS * 2 * 3);
  const arcT = new Float32Array(ARCS * SEGMENTS * 2);
  const arcStart = new Float32Array(ARCS * SEGMENTS * 2).fill(-100);
  const arcGeometry = new BufferGeometry();
  const arcPositionAttribute = new BufferAttribute(arcPositions, 3);
  const arcTAttribute = new BufferAttribute(arcT, 1);
  const arcStartAttribute = new BufferAttribute(arcStart, 1);
  arcGeometry.setAttribute("position", arcPositionAttribute);
  arcGeometry.setAttribute("aT", arcTAttribute);
  arcGeometry.setAttribute("aStart", arcStartAttribute);
  const arcs = new LineSegments(
    arcGeometry,
    new ShaderMaterial({
      transparent: true,
      depthWrite: false,
      blending: AdditiveBlending,
      uniforms: { uTime: uniforms.uTime, uVolt: uniforms.uVolt, uGain: uniforms.uGain },
      vertexShader: /* glsl */ `
        attribute float aT; attribute float aStart; uniform float uTime; varying float vGlow;
        void main() {
          float head = (uTime - aStart) / ${FLIGHT.toFixed(1)};
          float behind = head - aT;
          vGlow = behind > 0.0 && behind < 0.4 ? pow(1.0 - behind / 0.4, 2.0) : 0.0;
          vGlow *= smoothstep(1.4, 1.0, head);
          gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
        }`,
      fragmentShader: /* glsl */ `
        uniform vec3 uVolt; uniform float uGain; varying float vGlow;
        void main() { float a = vGlow * min(1.0, uGain); gl_FragColor = vec4(uVolt * a, a); }`,
    }),
  );
  arcs.frustumCulled = false;
  group.add(body, air, points, arcs);

  const axis = new Vector3(...AXIS);
  const cities = WORLD_CITIES.map(([lon, lat]) => new Vector3(...direction(lon, lat)));
  /** Where the camera is from the Earth's centre, in the globe's own turned frame. */
  const eye = new Vector3(0, 0, 1);
  const pending: { at: number; index: number }[] = [];
  const to = new Vector3();
  const at = new Vector3();
  let slot = 0;

  function send(clock: number): void {
    const seen = cities.filter((city) => city.dot(eye) > 0.5);
    const from = seen[Math.floor(next() * seen.length)];
    if (!from) {
      return;
    }
    // A laptop in view, a fair way off: likelier where more people are.
    let index = -1;
    for (let tries = 0; tries < 60 && index < 0; tries++) {
      const pick = Math.floor(next() * count);
      to.fromArray(positions, pick * 3).divideScalar(RADIUS);
      const apart = from.dot(to);
      if (to.dot(eye) > 0.5 && apart < 0.985 && apart > 0.1 && heat[pick]! > next() * 0.7) {
        index = pick;
      }
    }
    if (index < 0) {
      return;
    }
    const angle = from.angleTo(to);
    const s = slot++ % ARCS;
    for (let n = 0; n < SEGMENTS; n++) {
      for (let e = 0; e < 2; e++) {
        const t = (n + e) / SEGMENTS;
        const i = (s * SEGMENTS + n) * 2 + e;
        // Along the great circle, lifted off the ground in between.
        at.copy(from)
          .multiplyScalar(Math.sin((1 - t) * angle) / Math.sin(angle))
          .addScaledVector(to, Math.sin(t * angle) / Math.sin(angle))
          .multiplyScalar(RADIUS * (1.002 + Math.sin(Math.PI * t) * angle * 0.08));
        at.toArray(arcPositions, i * 3);
        arcT[i] = t;
        arcStart[i] = clock;
      }
    }
    for (const attribute of [arcPositionAttribute, arcTAttribute, arcStartAttribute]) {
      attribute.needsUpdate = true;
    }
    pending.push({ at: clock + FLIGHT, index });
  }

  return {
    group,
    turn: (angle) => group.quaternion.setFromAxisAngle(axis, angle),
    send,
    update(clock, shown, gain, scale, camera) {
      group.visible = shown > 0.004;
      uniforms.uTime.value = clock;
      uniforms.uGain.value = shown * gain;
      uniforms.uScale.value = scale;
      eye
        .copy(camera.position)
        .sub(group.position)
        .normalize()
        .applyQuaternion(group.quaternion.clone().invert());
      let woke = false;
      while (pending.length > 0 && pending[0]!.at <= clock) {
        wakeAt[pending.shift()!.index] = clock;
        woke = true;
      }
      if (woke) {
        wakeAttribute.needsUpdate = true;
      }
    },
    dispose() {
      for (const part of [body, air, points, arcs]) {
        part.geometry.dispose();
        part.material.dispose();
      }
    },
  };
}
