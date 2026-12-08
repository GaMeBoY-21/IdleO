import {
  ACESFilmicToneMapping,
  AdditiveBlending,
  BufferAttribute,
  BufferGeometry,
  Color,
  DirectionalLight,
  LineSegments,
  PerspectiveCamera,
  Plane,
  PMREMGenerator,
  Points,
  Raycaster,
  Scene,
  ShaderMaterial,
  SRGBColorSpace,
  Vector2,
  Vector3,
  WebGLRenderer,
} from "three";
import { RoomEnvironment } from "three/addons/environments/RoomEnvironment.js";
import { themes } from "@/design/tokens";
import { brightness, CITIES, coast, crowding, lights, PEOPLE, project, random } from "./india";
import { buildGlobe } from "./globe";
import { buildLaptop, type LaptopState } from "./laptop";
import { RADIUS } from "./world";

/**
 * The home page's journey (web/DESIGN.md "Marketing expression", ADR 0063, ADR 0066): one camera from Earth at night, turning,
 * down to India and into Bengaluru, to one host's laptop; the lid opens and its GPU wakes; the machine separates into the
 * sealed layers a job runs in; and back up to Earth, where hosts' laptops wake on every continent. The page's sections
 * are the stops: each `[data-stop]` names one, and scrolling between two moves the camera between their shots. Fixed
 * behind the page; it only adds to a page that is whole without it.
 */
const night = themes.dark;

export interface JourneyOptions {
  /** A phone or a weaker GPU: fewer points and no bloom. */
  lite: boolean;
  /** The device can't hold about 30 frames a second: the caller shows the still frame instead. */
  onSlow: () => void;
  /** The browser took the GPU away, as a phone does from a tab left in the background: the caller starts again. */
  onLost: () => void;
}

/** One stop's shot. `frame` is where the subject sits on the screen, in -1…1 from the centre. */
interface Shot {
  /** How much of it is the whole Earth (src/motion/globe.ts), 1, rather than India's own map, 0. */
  world: number;
  target: Vector3;
  distance: number;
  tilt: number;
  turn: number;
  frame: [number, number];
  open: number;
  wake: number;
  apart: number;
  focus: number;
  /** How bright the field is, and how often laptops wake (a second). */
  gain: number;
  rate: number;
  /** The stage's own opacity: it steps back behind sections that don't use it. */
  stage: number;
}

const [BX, BY] = project(77.59, 12.97);
const BEND = 0.0045;
/** The plane bends away like the Earth's surface; the laptop sits on the same curve. */
const bend = (x: number, y: number) => -(x * x + y * y) * BEND;
const LAPTOP = new Vector3(BX, BY, bend(BX, BY));
const LAPTOP_SCALE = 0.03;
const CENTRE = new Vector3(0.1, -0.2, 0);
const EARTH = new Vector3(0, 0, -RADIUS);

/**
 * The field: India's lights, spread as its people are (src/motion/india.ts), finer and more of them than the other
 * pages' fields, and the coastline traced in light; with how crowded each is, for its share of the light.
 */
function build(lite: boolean) {
  const next = random(21);
  const positions: number[] = [];
  const heat: number[] = [];
  const seeds: number[] = [];
  const border: number[] = [];
  const push = (x: number, y: number, edge: number, warm: number) => {
    positions.push(x, y, bend(x, y));
    heat.push(warm);
    seeds.push(next());
    border.push(edge);
  };
  for (const { x, y, heat: warm } of lights(lite ? 0.13 : 0.08, lite ? 60_000 : 18_000, next)) {
    push(x, y, 0, warm);
  }
  const line = coast(lite ? 0.08 : 0.05);
  for (let i = 0; i < line.length; i += 2) {
    push(line[i]!, line[i + 1]!, 1, 0);
  }
  return {
    positions: Float32Array.from(positions),
    heat: Float32Array.from(heat),
    seeds: Float32Array.from(seeds),
    border: Float32Array.from(border),
    crowd: crowding(positions, 3),
    count: heat.length,
    cities: CITIES.map(([lon, lat]) => project(lon, lat)),
  };
}

const POINT = /* glsl */ `
  attribute float aHeat; attribute float aSeed; attribute float aBorder; attribute float aWake; attribute float aCrowd;
  uniform float uTime; uniform float uPixel; uniform float uScale; uniform vec2 uMouse; uniform float uIntro;
  uniform float uGain; uniform float uMax;
  varying float vLight; varying float vWake; varying float vFlash; varying float vBorder; varying float vHeat;
  varying float vSize; varying float vCore;
  float perUnit; // pixels per unit of the plane at the point's depth, set by point()
  /**
   * The share of its light a point gives, from the light it spreads (in square pixels): one over how many lights share
   * its pixels where they crowd, so a city's core is as bright as its size says and never a clipped white blob.
   */
  float share(float lit) {
    return 1.0 / max(1.0, aCrowd * lit / (perUnit * perUnit));
  }
  void point(float grow) {
    vec3 p = position;
    float d = distance(p.xy, uMouse);
    float lean = exp(-d * d / 1.2);
    p.z += lean * 0.35;
    float order = aBorder > 0.5 ? aSeed * 0.3 : 0.2 + aSeed * 0.8;
    float on = smoothstep(order, order + 0.3, uIntro);
    float age = uTime - aWake;
    vWake = age >= 0.0 ? exp(-age / 7.0) : 0.0;
    vFlash = age >= 0.0 ? exp(-age * 1.6) : 0.0;
    float twinkle = 0.8 + 0.2 * sin(uTime * (0.5 + aSeed * 1.6) + aSeed * 40.0);
    vLight = on * (0.5 + aHeat * 0.45 + aBorder * 0.3) * twinkle * uGain + lean * 0.3;
    vBorder = aBorder; vHeat = aHeat;
    vec4 mv = modelViewMatrix * vec4(p, 1.0);
    gl_Position = projectionMatrix * mv;
    // Sized by depth, as a real light is, but never past a few pixels: close up, points stay sharp dots.
    perUnit = uScale / -mv.z;
    float world = 0.02 * (0.7 + aHeat * 0.5 + aBorder * 0.15 + vWake * 2.2);
    float least = uPixel * (1.3 + aHeat * 0.5 + aBorder * 0.3 + vWake * 4.0);
    vCore = clamp(world * perUnit, least, uMax * (1.0 + vWake));
    vSize = vCore * grow;
  }`;

/**
 * A soft glow over each city of 200,000 people or more, as wide and as bright as its size says (Mumbai's brightest, and
 * still well short of white over its core's own light), so the big cities read from orbit, where their breadth is a few
 * pixels. Gone as the camera comes close, where the city's own lights are enough.
 */
function cityGlows(uniforms: {
  uScale: { value: number };
  uGain: { value: number };
  uPixel: { value: number };
}) {
  const big = PEOPLE.filter(([, , people]) => people >= 200_000);
  const geometry = new BufferGeometry();
  geometry.setAttribute(
    "position",
    new BufferAttribute(Float32Array.from(big.flatMap(([x, y]) => [x, y, bend(x, y)])), 3),
  );
  geometry.setAttribute(
    "aGlow",
    new BufferAttribute(
      Float32Array.from(big, ([, , people]) => 0.6 * brightness(people) ** 2),
      1,
    ),
  );
  geometry.setAttribute(
    "aReach",
    new BufferAttribute(
      Float32Array.from(big, ([, , people]) => 0.15 + 0.008 * Math.sqrt(people / 1000)),
      1,
    ),
  );
  const material = new ShaderMaterial({
    transparent: true,
    depthWrite: false,
    blending: AdditiveBlending,
    uniforms: { ...uniforms, uWarm: { value: new Color(night.ink) } },
    vertexShader: /* glsl */ `
      attribute float aGlow; attribute float aReach;
      uniform float uScale; uniform float uGain; uniform float uPixel;
      varying float vGlow;
      void main() {
        vec4 mv = modelViewMatrix * vec4(position, 1.0);
        gl_Position = projectionMatrix * mv;
        float size = aReach * 2.0 * uScale / -mv.z;
        vGlow = aGlow * uGain * (1.0 - smoothstep(60.0 * uPixel, 160.0 * uPixel, size));
        gl_PointSize = vGlow > 0.003 ? size : 0.0;
      }`,
    fragmentShader: /* glsl */ `
      uniform vec3 uWarm; varying float vGlow;
      void main() {
        float r = length(gl_PointCoord - 0.5) * 2.0;
        float a = exp(-r * r * 5.0) * (1.0 - smoothstep(0.8, 1.0, r)) * vGlow;
        gl_FragColor = vec4(uWarm * a, a);
      }`,
  });
  const glows = new Points(geometry, material);
  glows.renderOrder = -2;
  return glows;
}

/** Where a point falls on the screen at this distance: what the stops are framed around. */
function screenPoint(camera: PerspectiveCamera, point: Vector3): Vector2 {
  const v = point.clone().project(camera);
  return new Vector2(v.x, v.y);
}

export function startJourney(stage: HTMLElement, options: JourneyOptions): { stop: () => void } {
  const renderer = new WebGLRenderer({ antialias: true, powerPreference: "high-performance" });
  renderer.setPixelRatio(Math.min(devicePixelRatio, options.lite ? 1.5 : 2));
  renderer.toneMapping = ACESFilmicToneMapping;
  renderer.outputColorSpace = SRGBColorSpace;
  renderer.setClearColor(new Color(night.canvas), 1);
  const canvas = renderer.domElement;
  canvas.setAttribute("aria-hidden", "true");
  stage.appendChild(canvas);

  const scene = new Scene();
  const pmrem = new PMREMGenerator(renderer);
  scene.environment = pmrem.fromScene(new RoomEnvironment(), 0.04).texture;
  scene.environmentIntensity = 0.32;
  const key = new DirectionalLight(0xffffff, 1.6);
  key.position.set(-4, -5, 6);
  scene.add(key);
  const camera = new PerspectiveCamera(32, 1, 0.01, 400);
  camera.up.set(0, 0, 1);

  const map = build(options.lite);
  const wakeAt = new Float32Array(map.count).fill(-100);
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new BufferAttribute(map.positions, 3));
  geometry.setAttribute("aHeat", new BufferAttribute(map.heat, 1));
  geometry.setAttribute("aSeed", new BufferAttribute(map.seeds, 1));
  geometry.setAttribute("aBorder", new BufferAttribute(map.border, 1));
  geometry.setAttribute("aCrowd", new BufferAttribute(map.crowd, 1));
  const wakeAttribute = new BufferAttribute(wakeAt, 1);
  geometry.setAttribute("aWake", wakeAttribute);

  const uniforms = {
    uTime: { value: 0 },
    uPixel: { value: renderer.getPixelRatio() },
    uScale: { value: 1 },
    uMouse: { value: new Vector2(99, 99) },
    uIntro: { value: 0 },
    uGain: { value: 1 },
    uMax: { value: 5 },
    uIdle: { value: new Color(night["ink-subtle"]) },
    uWarm: { value: new Color(night.ink) },
    uCoast: { value: new Color(night["ink-muted"]) },
    uVolt: { value: new Color(night.volt) },
  };
  // The lights themselves: sharp discs, a pixel of antialiasing at the edge.
  const core = new ShaderMaterial({
    transparent: true,
    depthWrite: false,
    blending: AdditiveBlending,
    uniforms,
    vertexShader: `${POINT}
      varying float vLit;
      void main() {
        point(1.0);
        gl_PointSize = vSize;
        // Its disc, less the antialiased rim, which for the smallest is most of it.
        vLit = vLight * share(0.785 * pow(max(vSize - 0.6, 0.5), 2.0));
      }`,
    fragmentShader: /* glsl */ `
      uniform vec3 uIdle; uniform vec3 uWarm; uniform vec3 uCoast; uniform vec3 uVolt;
      varying float vLit; varying float vWake; varying float vFlash; varying float vBorder; varying float vHeat;
      varying float vSize;
      void main() {
        // A pixel of antialiasing at the edge, less on the smallest, so a tiny light keeps its strength.
        float r = length(gl_PointCoord - 0.5) * vSize;
        float aa = clamp(vSize * 0.3, 0.4, 1.0);
        float disc = 1.0 - smoothstep(vSize * 0.5 - aa, vSize * 0.5, r);
        vec3 base = mix(uIdle, uWarm, clamp(vHeat * 1.3, 0.0, 1.0));
        base = mix(base, uCoast, vBorder * 0.6);
        vec3 colour = mix(base, uVolt, clamp(vWake * 1.6, 0.0, 1.0));
        float alpha = disc * clamp(vLit + vWake * 1.4, 0.0, 1.0);
        gl_FragColor = vec4(colour * alpha, alpha);
      }`,
  });
  // The bloom: a soft halo around the bright ones and the woken, gone when the points come close.
  const halo = new ShaderMaterial({
    transparent: true,
    depthWrite: false,
    blending: AdditiveBlending,
    uniforms,
    vertexShader: `${POINT}
      varying float vHalo;
      void main() {
        point(5.0 + vWake * 7.0);
        float size = min(vSize, 90.0 * uPixel);
        float close = 1.0 - smoothstep(uMax * 0.5, uMax, vCore / (1.0 + vWake));
        // Every light adds a little to the land's own glow, the cities and the coast more, each its share where they crowd;
        // the woken and their pulse in full.
        // (A glow's light is a sixth of its square's: exp(-6 r^2) over the disc.)
        float lit = (0.02 + vHeat * vHeat * 0.2 + vBorder * 0.06) * share(0.131 * size * size);
        vHalo = (lit + vWake * 0.8 + vFlash * 0.9) * close * uGain;
        gl_PointSize = vHalo > 0.01 ? size : 0.0;
      }`,
    fragmentShader: /* glsl */ `
      uniform vec3 uWarm; uniform vec3 uCoast; uniform vec3 uVolt;
      varying float vHalo; varying float vWake; varying float vFlash; varying float vBorder;
      void main() {
        vec2 c = gl_PointCoord - 0.5;
        float r = length(c) * 2.0;
        float glow = exp(-r * r * 6.0);
        float ring = vFlash * exp(-pow((r - (1.0 - vFlash) * 0.9) * 9.0, 2.0)) * 0.8;
        vec3 colour = mix(mix(uWarm, uCoast, vBorder), uVolt, clamp(vWake * 2.0, 0.0, 1.0));
        float alpha = (glow + ring) * vHalo;
        gl_FragColor = vec4(colour * alpha, alpha);
      }`,
  });
  const points = new Points(geometry, core);
  scene.add(points);
  const india: Points[] = [points];
  if (!options.lite) {
    const bloom = new Points(geometry, halo);
    bloom.renderOrder = -1;
    india.push(bloom, cityGlows(uniforms));
    scene.add(...india.slice(1));
  }
  const globe = buildGlobe(options.lite, renderer.getPixelRatio());
  scene.add(globe.group);

  // A renter's job travelling from their city to the laptop that takes it: a comet along a lifted arc.
  const ARCS = 32;
  const SEGMENTS = 48;
  const arcPositions = new Float32Array(ARCS * SEGMENTS * 2 * 3);
  const arcT = new Float32Array(ARCS * SEGMENTS * 2);
  const arcStart = new Float32Array(ARCS * SEGMENTS * 2).fill(-100);
  const arcGeometry = new BufferGeometry();
  arcGeometry.setAttribute("position", new BufferAttribute(arcPositions, 3));
  arcGeometry.setAttribute("aT", new BufferAttribute(arcT, 1));
  const arcStartAttribute = new BufferAttribute(arcStart, 1);
  arcGeometry.setAttribute("aStart", arcStartAttribute);
  const arcMaterial = new ShaderMaterial({
    transparent: true,
    depthWrite: false,
    blending: AdditiveBlending,
    uniforms: { uTime: uniforms.uTime, uVolt: uniforms.uVolt, uGain: uniforms.uGain },
    vertexShader: /* glsl */ `
      attribute float aT; attribute float aStart; uniform float uTime; varying float vGlow;
      void main() {
        float head = (uTime - aStart) / 1.5;
        float behind = head - aT;
        vGlow = behind > 0.0 && behind < 0.3 ? pow(1.0 - behind / 0.3, 2.0) : 0.0;
        vGlow *= smoothstep(1.3, 1.0, head);
        gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
      }`,
    fragmentShader: /* glsl */ `
      uniform vec3 uVolt; uniform float uGain; varying float vGlow;
      void main() { float a = vGlow * min(1.0, uGain); gl_FragColor = vec4(uVolt * a, a); }`,
  });
  scene.add(new LineSegments(arcGeometry, arcMaterial));

  const laptop = buildLaptop();
  laptop.group.position.copy(LAPTOP);
  laptop.group.rotation.z = -0.35;
  laptop.group.scale.setScalar(LAPTOP_SCALE);
  scene.add(laptop.group);
  const laptopState: LaptopState = { open: 0, wake: 0, apart: 0, focus: -1 };

  // The shots, and where on the page each is reached.
  // Everything is measured by the stage, never the window: a phone's window changes height as its address bar comes and
  // goes, and the stage, as tall as it gets, doesn't.
  const size = { width: Math.max(1, stage.clientWidth), height: Math.max(1, stage.clientHeight) };
  const wide = () => size.width / size.height > 1.05 && size.width >= 768;
  const fit = (aspect: number, share: number) => {
    // The camera distance at which India (about 28 by 30) fills `share` of the screen's height, or of a column's width.
    const tan = Math.tan((camera.fov * Math.PI) / 360);
    const byHeight = 30 / (share * 2 * tan);
    const byWidth = 28 / ((wide() ? 0.5 : 0.94) * 2 * tan * aspect);
    return Math.max(byHeight, byWidth);
  };
  /** The camera's distance from the Earth's centre at which it fills `share` of the height, or of a column's width. */
  const whole = (aspect: number, share: number) => {
    const tan = Math.tan((camera.fov * Math.PI) / 360);
    const filled = Math.min(share, (wide() ? 0.44 : 0.9) * aspect);
    return RADIUS / Math.sin(Math.atan(filled * tan));
  };
  function framed(name: string, step: number, steps: number): Shot {
    const w = wide();
    const aspect = size.width / size.height;
    const base: Shot = {
      world: 0,
      target: CENTRE.clone(),
      distance: fit(aspect, w ? 0.86 : 0.38),
      tilt: 0.36,
      turn: 0,
      frame: w ? [0.44, 0.02] : [0, 0.33],
      open: 0,
      wake: 0,
      apart: 0,
      focus: -1,
      gain: 1,
      rate: 7,
      stage: 1,
    };
    const earth: Shot = {
      ...base,
      world: 1,
      target: EARTH.clone(),
      distance: whole(aspect, w ? 0.84 : 0.4),
      tilt: 0.12,
      frame: w ? [0.47, 0.02] : [0, 0.33],
    };
    const laptopAt = LAPTOP.clone().add(new Vector3(0, 0.02, 0.012));
    // A narrow screen sees the close shots from further back, so the laptop and its layers fit across it.
    const near = w ? 1 : Math.min(2.2, 1.15 / aspect);
    switch (name) {
      case "india":
        return {
          ...base,
          target: new Vector3(-1.6, -4.5, 0),
          distance: base.distance * 0.52,
          tilt: 0.78,
          turn: 0.22,
          frame: w ? [0.34, -0.05] : [0, 0.34],
          rate: 3,
        };
      case "city":
        return {
          ...base,
          target: LAPTOP.clone(),
          distance: near * 1.05,
          tilt: 0.92,
          turn: 0.5,
          frame: w ? [-0.32, 0] : [0, 0.34],
          wake: 0.2,
          rate: 1.2,
        };
      case "laptop":
        return {
          ...base,
          target: laptopAt,
          distance: near * 0.42,
          tilt: 1.02,
          turn: 0.86,
          frame: w ? [0.3, -0.04] : [0, 0.3],
          wake: 0.15,
          rate: 0.6,
        };
      case "open":
        return {
          ...base,
          target: laptopAt.clone().add(new Vector3(0, 0.012, 0.02)),
          distance: near * 0.3,
          tilt: 1.16,
          turn: 0.72,
          frame: w ? [-0.3, -0.02] : [0, 0.3],
          open: 1,
          wake: 1,
          rate: 0.6,
        };
      case "layers": {
        const t = steps > 1 ? step / (steps - 1) : 1;
        return {
          ...base,
          target: laptopAt.clone().add(new Vector3(0, 0, 0.03 + t * 0.02)),
          distance: near * (0.5 + t * 0.06),
          tilt: 0.98,
          turn: 1.0 + t * 0.5,
          frame: w ? [0.3, -0.04] : [0, 0.3],
          open: 1,
          wake: 1,
          apart: 0.35 + t * 0.65,
          focus: step,
          rate: 0.6,
        };
      }
      case "host":
        return {
          ...earth,
          distance: earth.distance * 1.02,
          turn: -0.18,
          frame: w ? [-0.42, 0.02] : [0, 0.46],
          open: 1,
          wake: 1,
          rate: 9,
          gain: 1.1,
        };
      case "rest":
        return {
          ...earth,
          distance: earth.distance * 1.1,
          turn: -0.3,
          open: 1,
          wake: 1,
          stage: 0,
          rate: 2,
        };
      case "calm":
        return {
          ...earth,
          distance: earth.distance * 1.12,
          turn: -0.35,
          frame: w ? [0.52, -0.02] : [0, 0.5],
          gain: 0.75,
          rate: 1.4,
          open: 1,
          wake: 1,
        };
      default:
        return earth;
    }
  }
  /**
   * On a phone each stop has its own window at its top (`.jr-art`), clear of its words and panel: the subject is framed in
   * the window wherever the scroll has it, so it moves with its section and nothing is ever drawn behind the cards.
   */
  const windows = new Map<string, HTMLElement>();
  function shot(name: string, step: number, steps: number): Shot {
    const chosen = framed(name, step, steps);
    const art = wide() ? undefined : windows.get(name);
    if (art) {
      const box = art.getBoundingClientRect();
      chosen.frame = [0, 1 - (2 * (box.top + box.height / 2)) / size.height];
    }
    return chosen;
  }
  /** Where on the page each shot is reached; on a phone, `enter` marks where a stop's window rises into view. */
  let anchors: { at: number; name: string; step: number; steps: number; enter?: boolean }[] = [];
  function measure(): void {
    anchors = [];
    windows.clear();
    const phone = !wide();
    for (const section of document.querySelectorAll<HTMLElement>("[data-stop]")) {
      const top = section.getBoundingClientRect().top + scrollY;
      const steps = Number(section.dataset.steps ?? 1);
      const name = section.dataset.stop!;
      const art = section.querySelector<HTMLElement>(".jr-art, .jr-hero-art");
      if (art) {
        windows.set(name, art);
      }
      if (phone && anchors.length > 0) {
        anchors.push({ at: Math.max(0, top - size.height), name, step: 0, steps, enter: true });
      }
      // On a phone a stop's steps play while its window is on the screen, and end before the next stop's window rises.
      const span = Math.max(
        1,
        phone
          ? Math.min(size.height * 0.6, section.offsetHeight - size.height - 20)
          : section.offsetHeight - size.height,
      );
      for (let step = 0; step < steps; step++) {
        anchors.push({
          at: top + (steps > 1 ? (span * step) / (steps - 1) : 0) - (phone ? 0 : size.height * 0.15),
          name,
          step,
          steps,
        });
      }
    }
    anchors.sort((a, b) => a.at - b.at);
  }

  function aim(from: Shot, to: Shot, t: number): Shot {
    const e = t * t * t * (t * (t * 6 - 15) + 10);
    // Zoom at a steady pace (by the logarithm of the distance), and keep the next subject in view while doing it.
    const distance = from.distance * Math.pow(to.distance / from.distance, e);
    const span = from.distance - to.distance;
    const track = Math.abs(span) > 1e-6 ? Math.min(1, Math.max(0, (from.distance - distance) / span)) : e;
    const mix = (a: number, b: number) => a + (b - a) * e;
    return {
      world: mix(from.world, to.world),
      target: from.target.clone().lerp(to.target, span > 0 ? track : e),
      distance,
      tilt: mix(from.tilt, to.tilt),
      turn: mix(from.turn, to.turn),
      frame: [mix(from.frame[0], to.frame[0]), mix(from.frame[1], to.frame[1])],
      open: mix(from.open, to.open),
      wake: mix(from.wake, to.wake),
      apart: mix(from.apart, to.apart),
      focus: t < 0.5 ? from.focus : to.focus,
      gain: mix(from.gain, to.gain),
      rate: mix(from.rate, to.rate),
      stage: mix(from.stage, to.stage),
    };
  }
  function wanted(): Shot {
    if (anchors.length === 0) {
      return shot("orbit", 0, 1);
    }
    const y = scrollY;
    let i = 0;
    while (i < anchors.length - 1 && anchors[i + 1]!.at <= y) {
      i++;
    }
    const a = anchors[i]!;
    const b = anchors[Math.min(anchors.length - 1, i + 1)]!;
    const t = Math.min(1, Math.max(0, (y - a.at) / Math.max(1, b.at - a.at)));
    // A phone holds a stop's shot, in its window, until the next stop's window rises into view; then the camera moves to
    // the next subject, from the one window to the other. A stop's words sit on the canvas itself, so the subject only
    // ever passes behind them.
    if (b.enter) {
      return shot(a.name, a.step, a.steps);
    }
    if (a.enter) {
      const held = anchors[i - 1] ?? a;
      const to = shot(b.name, b.step, b.steps);
      return aim(shot(held.name, held.step, held.steps), to, t);
    }
    const from = shot(a.name, a.step, a.steps);
    if (b === a || y <= a.at) {
      return from;
    }
    return aim(from, shot(b.name, b.step, b.steps), t);
  }

  // The camera follows the wanted shot on a spring, so a jump in the scroll is still one smooth move.
  let now: Shot = shot("orbit", 0, 1);
  let drift = 0;
  const follow = (a: number, b: number, k: number) => a + (b - a) * k;
  function place(dt: number): void {
    const goal = wanted();
    const k = 1 - Math.exp(-dt * 6);
    now = {
      ...goal,
      world: follow(now.world, goal.world, k),
      target: now.target.clone().lerp(goal.target, k),
      distance: Math.exp(follow(Math.log(now.distance), Math.log(goal.distance), k)),
      tilt: follow(now.tilt, goal.tilt, k),
      turn: follow(now.turn, goal.turn, k),
      // On a phone the subject is held in its window exactly, never trailing it under the words as the page scrolls.
      frame: wide()
        ? [follow(now.frame[0], goal.frame[0], k), follow(now.frame[1], goal.frame[1], k)]
        : goal.frame,
      open: follow(now.open, goal.open, k),
      wake: follow(now.wake, goal.wake, k),
      apart: follow(now.apart, goal.apart, k),
      gain: follow(now.gain, goal.gain, k),
      rate: goal.rate,
      stage: follow(now.stage, goal.stage, k),
      focus: goal.focus,
    };
    const { target, distance, tilt } = now;
    const turn = now.turn + pointer.x * 0.05;
    const lean = tilt + pointer.y * 0.03;
    camera.position.set(
      target.x + Math.sin(turn) * Math.sin(lean) * distance,
      target.y - Math.cos(turn) * Math.sin(lean) * distance,
      target.z + Math.cos(lean) * distance,
    );
    camera.near = distance * 0.02;
    camera.far = distance * 40 + 80;
    camera.lookAt(target);
    // Put the subject where the stop frames it: the view shifts by the difference, in pixels.
    const { width, height } = size;
    camera.clearViewOffset();
    camera.updateProjectionMatrix();
    const at = screenPoint(camera, target);
    camera.setViewOffset(
      width,
      height,
      ((at.x - now.frame[0]) * width) / 2,
      (-(at.y - now.frame[1]) * height) / 2,
      width,
      height,
    );
    camera.updateProjectionMatrix();
    uniforms.uScale.value =
      (height * renderer.getPixelRatio()) / (2 * Math.tan((camera.fov * Math.PI) / 360));
    // The globe turns while it's all there is, and India comes round to face the camera as it closes in: the one map fades
    // into the other where they meet.
    const apart = 1 - Math.min(1, now.world * 1.6);
    uniforms.uGain.value = now.gain * apart;
    for (const part of india) {
      part.visible = apart > 0.004;
    }
    if (goal.world > 0.98) {
      drift = ((drift + dt * 0.05 + Math.PI) % (Math.PI * 2)) - Math.PI;
    }
    globe.turn(drift * now.world * now.world);
    globe.update(
      clock,
      Math.min(1, now.world * 1.6) * uniforms.uIntro.value,
      now.gain,
      uniforms.uScale.value,
      camera,
    );
    canvas.style.opacity = String(now.stage);
    laptopState.open = now.open;
    laptopState.wake = now.wake;
    laptopState.apart = now.apart;
    laptopState.focus = now.focus;
    // The sandbox's list lights the layer the camera is on.
    const active = now.apart > 0.3 ? Math.round(now.focus) : -1;
    if (active !== lit) {
      lit = active;
      for (const item of document.querySelectorAll<HTMLElement>("[data-layer-step]")) {
        item.toggleAttribute("data-active", Number(item.dataset.layerStep) === active);
      }
    }
  }
  let lit = -2;

  // Jobs arriving: a pulse from a city to a laptop, which wakes as it lands; laptops near cities wake more often.
  const next = random(5);
  let slot = 0;
  let clock = 0;
  const pending: { at: number; index: number }[] = [];
  function sendJob(): void {
    let target = 0;
    for (let tries = 0; tries < 8; tries++) {
      target = Math.floor(next() * map.count);
      if (map.border[target] === 0 && map.heat[target]! > next() * 0.7) {
        break;
      }
    }
    const [cx, cy] = map.cities[Math.floor(next() * map.cities.length)]!;
    const tx = map.positions[target * 3]!;
    const ty = map.positions[target * 3 + 1]!;
    const lift = Math.hypot(tx - cx, ty - cy) * 0.2 + 0.05;
    const s = slot++ % ARCS;
    for (let n = 0; n < SEGMENTS; n++) {
      for (let e = 0; e < 2; e++) {
        const t = (n + e) / SEGMENTS;
        const i = (s * SEGMENTS + n) * 2 + e;
        const x = cx + (tx - cx) * t;
        const y = cy + (ty - cy) * t;
        arcPositions[i * 3] = x;
        arcPositions[i * 3 + 1] = y;
        arcPositions[i * 3 + 2] = bend(x, y) + Math.sin(Math.PI * t) * lift;
        arcT[i] = t;
        arcStart[i] = clock;
      }
    }
    arcGeometry.attributes.position!.needsUpdate = true;
    arcGeometry.attributes.aT!.needsUpdate = true;
    arcStartAttribute.needsUpdate = true;
    pending.push({ at: clock + 1.5, index: target });
  }

  const pointer = { x: 0, y: 0, tx: 0, ty: 0 };
  const raycaster = new Raycaster();
  const ground = new Plane(new Vector3(0, 0, 1), 0);
  const hit = new Vector3();
  let screenMouse: Vector2 | null = null;
  const onMove = (event: PointerEvent) => {
    pointer.tx = (event.clientX / innerWidth) * 2 - 1;
    pointer.ty = -((event.clientY / innerHeight) * 2 - 1);
    screenMouse = new Vector2(pointer.tx, pointer.ty);
  };
  addEventListener("pointermove", onMove, { passive: true });

  function resize(): void {
    const width = Math.max(1, stage.clientWidth);
    const height = Math.max(1, stage.clientHeight);
    // Setting a canvas's size empties it: only when it changed, and drawn again at once, so no frame is ever blank.
    const changed = width !== size.width || height !== size.height || camera.aspect === 1;
    size.width = width;
    size.height = height;
    if (changed) {
      renderer.setSize(width, height, false);
      camera.aspect = width / height;
    }
    uniforms.uMax.value = 5 * renderer.getPixelRatio();
    measure();
    if (changed && clock > 0) {
      place(0);
      renderer.render(scene, camera);
    }
  }
  resize();
  const watch = new ResizeObserver(resize);
  watch.observe(document.body);
  watch.observe(stage);
  canvas.addEventListener("webglcontextlost", options.onLost);

  let running = true;
  let frame = 0;
  let last = performance.now();
  const samples: number[] = [];
  let nextJob = 0.6;
  function tick(time: number): void {
    if (!running) {
      return;
    }
    frame = requestAnimationFrame(tick);
    const dt = Math.min(0.05, (time - last) / 1000);
    if (clock > 1.2 && samples.length < 90) {
      samples.push(time - last);
      if (samples.length === 90 && [...samples].sort((a, b) => a - b)[45]! > 28) {
        options.onSlow();
        return;
      }
    }
    last = time;
    if (document.hidden) {
      return;
    }
    clock += dt;
    uniforms.uTime.value = clock;
    uniforms.uIntro.value = Math.min(1, clock / 2.4);
    pointer.x += (pointer.tx - pointer.x) * 0.05;
    pointer.y += (pointer.ty - pointer.y) * 0.05;
    place(dt);
    while (clock > nextJob) {
      if (now.world > 0.5) {
        globe.send(clock);
      } else {
        sendJob();
      }
      nextJob += (0.4 + next() * 1.2) / Math.max(0.2, now.rate);
    }
    let woke = false;
    while (pending.length > 0 && pending[0]!.at <= clock) {
      wakeAt[pending.shift()!.index] = clock;
      woke = true;
    }
    if (woke) {
      wakeAttribute.needsUpdate = true;
    }
    if (screenMouse) {
      raycaster.setFromCamera(screenMouse, camera);
      if (now.world < 0.2 && raycaster.ray.intersectPlane(ground, hit)) {
        uniforms.uMouse.value.set(hit.x, hit.y);
      }
    }
    laptop.update(laptopState, clock);
    if (now.stage > 0.01) {
      renderer.render(scene, camera);
    }
  }
  frame = requestAnimationFrame(tick);
  requestAnimationFrame(() => stage.setAttribute("data-ready", ""));

  return {
    stop() {
      running = false;
      cancelAnimationFrame(frame);
      watch.disconnect();
      removeEventListener("pointermove", onMove);
      canvas.removeEventListener("webglcontextlost", options.onLost);
      globe.dispose();
      renderer.dispose();
      canvas.remove();
    },
  };
}
