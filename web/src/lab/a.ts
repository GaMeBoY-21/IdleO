import {
  AdditiveBlending,
  BoxGeometry,
  BufferAttribute,
  BufferGeometry,
  Color,
  Group,
  LineSegments,
  Mesh,
  MeshBasicMaterial,
  PerspectiveCamera,
  Plane,
  PlaneGeometry,
  Points,
  Raycaster,
  Scene,
  ShaderMaterial,
  Vector2,
  Vector3,
  WebGLRenderer,
} from "three";
import { themes } from "@/design/tokens";
import { CITIES, random } from "@/motion/india";
import { gsap, magneticButtons, pointer, reduced, ScrollTrigger, smoothScroll } from "./feel";
import { OUTLINE } from "@/motion/outline";

/**
 * Direction A, "From orbit to your job": India at night from orbit, a light field built from its real outline (Natural
 * Earth, India's point of view), idle laptops dim and waking in volt as jobs arrive, pulses travelling between cities.
 * The first scroll is one camera move down into a city, to one laptop.
 */
const night = themes.dark;
const CENTRE = [82.6, 22.6] as const;
const COS = Math.cos((CENTRE[1] * Math.PI) / 180);
const project = (lon: number, lat: number): [number, number] => [(lon - CENTRE[0]) * COS, lat - CENTRE[1]];

// The outline's rings on the plane, and their edges banded by height for a fast inside test.
const RINGS = OUTLINE.map((flat) => {
  const ring: [number, number][] = [];
  for (let i = 0; i < flat.length; i += 2) {
    ring.push(project(flat[i]!, flat[i + 1]!));
  }
  return ring;
});
const EDGES: [number, number, number, number][] = RINGS.flatMap((ring) =>
  ring.map((point, i) => {
    const prev = ring[(i + ring.length - 1) % ring.length]!;
    return [point[0], point[1], prev[0], prev[1]] as [number, number, number, number];
  }),
);
const LOW = Math.min(...EDGES.map((e) => Math.min(e[1], e[3])));
const HIGH = Math.max(...EDGES.map((e) => Math.max(e[1], e[3])));
const BANDS = 128;
const band = (y: number) => Math.min(BANDS - 1, Math.max(0, Math.floor(((y - LOW) / (HIGH - LOW)) * BANDS)));
const BANDED: (typeof EDGES)[] = Array.from({ length: BANDS }, () => []);
for (const edge of EDGES) {
  for (let k = band(Math.min(edge[1], edge[3])); k <= band(Math.max(edge[1], edge[3])); k++) {
    BANDED[k]!.push(edge);
  }
}
function inside(x: number, y: number): boolean {
  if (y < LOW || y >= HIGH) {
    return false;
  }
  let hit = false;
  for (const [xi, yi, xj, yj] of BANDED[band(y)]!) {
    if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) {
      hit = !hit;
    }
  }
  return hit;
}

const cities = CITIES.map(([lon, lat, weight]) => [...project(lon, lat), weight] as const);
const warmth = (x: number, y: number) =>
  Math.min(
    1,
    cities.reduce((sum, [cx, cy, w]) => sum + w * Math.exp(-((x - cx) ** 2 + (y - cy) ** 2) / 0.9), 0),
  );

/** The field: a jittered grid inside the outline, the border traced in light, and the cities' own clusters. */
function build() {
  const next = random(21);
  const positions: number[] = [];
  const heat: number[] = [];
  const seeds: number[] = [];
  const border: number[] = [];
  const push = (x: number, y: number, edge: number) => {
    positions.push(x, y, 0);
    heat.push(warmth(x, y));
    seeds.push(next());
    border.push(edge);
  };
  const spacing = 0.15;
  for (let y = LOW; y <= HIGH; y += spacing * 0.866) {
    const row = Math.round(y / spacing);
    for (let x = -16; x <= 16; x += spacing) {
      const px = x + (row % 2 ? spacing / 2 : 0) + (next() - 0.5) * spacing * 0.6;
      const py = y + (next() - 0.5) * spacing * 0.6;
      if (inside(px, py)) {
        push(px, py, 0);
      }
    }
  }
  for (const ring of RINGS) {
    for (let i = 0; i < ring.length; i++) {
      const [x0, y0] = ring[i]!;
      const [x1, y1] = ring[(i + 1) % ring.length]!;
      const steps = Math.max(1, Math.round(Math.hypot(x1 - x0, y1 - y0) / 0.07));
      for (let s = 0; s < steps; s++) {
        push(x0 + ((x1 - x0) * s) / steps, y0 + ((y1 - y0) * s) / steps, 1);
      }
    }
  }
  for (const [cx, cy, w] of cities) {
    for (let i = 0; i < Math.round(w * 520); i++) {
      const angle = next() * Math.PI * 2;
      const radius = Math.sqrt(-2 * Math.log(1 - next() * 0.985)) * 0.32;
      const px = cx + Math.cos(angle) * radius;
      const py = cy + Math.sin(angle) * radius;
      if (inside(px, py)) {
        push(px, py, 0);
      }
    }
  }
  return {
    positions: Float32Array.from(positions),
    heat: Float32Array.from(heat),
    seeds: Float32Array.from(seeds),
    border: Float32Array.from(border),
    count: heat.length,
  };
}

const host = document.querySelector<HTMLElement>(".lab-stage")!;
const renderer = new WebGLRenderer({ antialias: true, alpha: false, powerPreference: "high-performance" });
renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
renderer.setClearColor(new Color(night.canvas));
host.appendChild(renderer.domElement);
const scene = new Scene();
const camera = new PerspectiveCamera(32, 1, 0.05, 400);

const map = build();
const wakeAt = new Float32Array(map.count).fill(-100);
const geometry = new BufferGeometry();
geometry.setAttribute("position", new BufferAttribute(map.positions, 3));
geometry.setAttribute("aHeat", new BufferAttribute(map.heat, 1));
geometry.setAttribute("aSeed", new BufferAttribute(map.seeds, 1));
geometry.setAttribute("aBorder", new BufferAttribute(map.border, 1));
const wakeAttribute = new BufferAttribute(wakeAt, 1);
geometry.setAttribute("aWake", wakeAttribute);

// The plane bends away like the Earth's surface, so from orbit India sits on a curve.
const CURVE = /* glsl */ `
  vec3 curved(vec3 p) { return vec3(p.xy, p.z - dot(p.xy, p.xy) * 0.0045); }
`;
const pointsMaterial = new ShaderMaterial({
  transparent: true,
  depthWrite: false,
  blending: AdditiveBlending,
  uniforms: {
    uTime: { value: 0 },
    uPixel: { value: renderer.getPixelRatio() },
    uMouse: { value: new Vector2(99, 99) },
    uIntro: { value: 0 },
    uIdle: { value: new Color(night["ink-subtle"]) },
    uWarm: { value: new Color(night["ink-muted"]) },
    uVolt: { value: new Color(night.volt) },
    uDive: { value: 0 },
    uFar: { value: 1 },
  },
  vertexShader: /* glsl */ `
    attribute float aHeat; attribute float aSeed; attribute float aBorder; attribute float aWake;
    uniform float uTime; uniform float uPixel; uniform vec2 uMouse; uniform float uIntro; uniform float uDive; uniform float uFar;
    varying float vLight; varying float vWake; varying float vBorder; varying float vHeat;
    ${CURVE}
    void main() {
      vec3 p = position;
      float d = distance(p.xy, uMouse);
      float lean = exp(-d * d / 1.4);
      p.z += lean * 0.45;
      // Appear from the border inward, as lights coming on.
      float order = aBorder > 0.5 ? 0.0 : 0.25 + aSeed * 0.75;
      float on = smoothstep(order, order + 0.25, uIntro);
      float age = uTime - aWake;
      vWake = age > 0.0 ? exp(-age / 5.0) + exp(-age * 3.0) * 0.8 : 0.0;
      float twinkle = 0.75 + 0.25 * sin(uTime * (0.6 + aSeed * 1.8) + aSeed * 40.0);
      vLight = (on * (0.34 + aHeat * 0.7 + aBorder * 0.5) * twinkle + lean * 0.6) * uFar;
      vBorder = aBorder; vHeat = aHeat;
      vec4 mv = modelViewMatrix * vec4(curved(p), 1.0);
      gl_Position = projectionMatrix * mv;
      float size = (0.9 + aHeat * 0.9 + aBorder * 0.25 + vWake * 4.0) * (1.0 + lean * 0.8);
      gl_PointSize = clamp(size * uPixel * (52.0 / -mv.z), 2.0 * uPixel, 30.0);
    }`,
  fragmentShader: /* glsl */ `
    uniform vec3 uIdle; uniform vec3 uWarm; uniform vec3 uVolt;
    varying float vLight; varying float vWake; varying float vBorder; varying float vHeat;
    void main() {
      vec2 c = gl_PointCoord - 0.5;
      float r = length(c);
      float disc = smoothstep(0.5, 0.0, r);
      float core = smoothstep(0.18, 0.0, r);
      vec3 base = mix(uIdle, uWarm, clamp(vHeat + vBorder * 0.5, 0.0, 1.0));
      vec3 colour = mix(base, uVolt, clamp(vWake, 0.0, 1.0));
      float alpha = (disc * 0.55 + core * 0.45) * clamp(vLight + vWake * 1.2, 0.0, 1.6);
      gl_FragColor = vec4(colour * alpha, alpha);
    }`,
});
const points = new Points(geometry, pointsMaterial);
scene.add(points);

// Pulses: a renter's job travelling from their city to the laptop that takes it, a short comet along a lifted arc.
const ARCS = 24;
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
  uniforms: { uTime: { value: 0 }, uVolt: { value: new Color(night.volt) } },
  vertexShader: /* glsl */ `
    attribute float aT; attribute float aStart; uniform float uTime; varying float vGlow;
    ${CURVE}
    void main() {
      float head = (uTime - aStart) / 1.7;
      float behind = head - aT;
      vGlow = behind > 0.0 && behind < 0.35 ? pow(1.0 - behind / 0.35, 2.0) : 0.0;
      vGlow *= smoothstep(1.35, 1.0, head);
      gl_Position = projectionMatrix * modelViewMatrix * vec4(curved(position), 1.0);
    }`,
  fragmentShader: /* glsl */ `
    uniform vec3 uVolt; varying float vGlow;
    void main() { gl_FragColor = vec4(uVolt * vGlow, vGlow); }`,
});
scene.add(new LineSegments(arcGeometry, arcMaterial));

// The atmosphere's rim behind the curve, faint.
const haze = new Mesh(
  new PlaneGeometry(120, 120),
  new ShaderMaterial({
    transparent: true,
    depthWrite: false,
    uniforms: { uVolt: { value: new Color(night.volt) } },
    vertexShader: /* glsl */ `varying vec2 vUv; void main() { vUv = uv; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }`,
    fragmentShader: /* glsl */ `
      uniform vec3 uVolt; varying vec2 vUv;
      void main() {
        float d = distance(vUv, vec2(0.5, 0.5));
        float rim = exp(-pow((d - 0.21) / 0.03, 2.0)) * 0.05;
        gl_FragColor = vec4(uVolt * rim, rim);
      }`,
  }),
);
haze.position.z = -6;
scene.add(haze);

const next = random(5);
let arcSlot = 0;
function sendJob(now: number): void {
  const [cx, cy] = cities[Math.floor(next() * cities.length)]!;
  const target = Math.floor(next() * map.count);
  const tx = map.positions[target * 3]!;
  const ty = map.positions[target * 3 + 1]!;
  const lift = Math.hypot(tx - cx, ty - cy) * 0.22;
  const slot = arcSlot++ % ARCS;
  for (let s = 0; s < SEGMENTS; s++) {
    for (let e = 0; e < 2; e++) {
      const t = (s + e) / SEGMENTS;
      const i = (slot * SEGMENTS + s) * 2 + e;
      arcPositions[i * 3] = cx + (tx - cx) * t;
      arcPositions[i * 3 + 1] = cy + (ty - cy) * t;
      arcPositions[i * 3 + 2] = Math.sin(Math.PI * t) * lift;
      arcT[i] = t;
      arcStart[i] = now;
    }
  }
  arcGeometry.attributes.position!.needsUpdate = true;
  arcGeometry.attributes.aT!.needsUpdate = true;
  arcStartAttribute.needsUpdate = true;
  // The laptop wakes as the job lands, and a few around it are already busy.
  setTimeout(() => {
    wakeAt[target] = clock;
    wakeAttribute.needsUpdate = true;
  }, 1500);
}

// The one laptop the dive reaches: a point in Bengaluru, drawn as a laptop once the camera is close.
const [bx, by] = project(77.59, 12.97);
const laptop = new Group();
const body = new MeshBasicMaterial({ color: new Color(night["surface-3"]), transparent: true, opacity: 0 });
const lid = new Mesh(new BoxGeometry(0.06, 0.004, 0.04), body);
const base = new Mesh(new BoxGeometry(0.06, 0.04, 0.003), body);
lid.position.set(0, 0.02, 0.02);
lid.rotation.x = Math.PI / 2 - 0.25;
const screen = new Mesh(
  new PlaneGeometry(0.054, 0.034),
  new MeshBasicMaterial({
    color: new Color(night.volt),
    transparent: true,
    opacity: 0,
    blending: AdditiveBlending,
  }),
);
screen.position.set(0, 0.0175, 0.022);
screen.rotation.x = Math.PI / 2 - 0.25;
const glow = new Mesh(
  new PlaneGeometry(0.5, 0.5),
  new ShaderMaterial({
    transparent: true,
    depthWrite: false,
    blending: AdditiveBlending,
    uniforms: { uVolt: { value: new Color(night.volt) }, uOn: { value: 0 } },
    vertexShader: /* glsl */ `varying vec2 vUv; void main() { vUv = uv; gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0); }`,
    fragmentShader: /* glsl */ `uniform vec3 uVolt; uniform float uOn; varying vec2 vUv;
      void main() { float g = exp(-pow(distance(vUv, vec2(0.5)) * 5.0, 2.0)) * uOn; gl_FragColor = vec4(uVolt * g, g); }`,
  }),
);
laptop.add(base, lid, screen, glow);
laptop.position.set(bx, by, 0.002);
scene.add(laptop);
const ORBIT = { target: new Vector3(0.6, -1.2, 0), distance: 50, tilt: 0.42, shift: 0.21 };
const DIVE = { target: new Vector3(bx, by, 0), distance: 1.4, tilt: 1.12, shift: 0 };
const view = { dive: 0 };

function place(width: number, height: number, mx: number, my: number): void {
  const p = view.dive;
  const ease = p * p * (3 - 2 * p);
  const target = ORBIT.target.clone().lerp(DIVE.target, Math.min(1, ease * 1.15));
  const distance = ORBIT.distance * Math.pow(DIVE.distance / ORBIT.distance, ease);
  const tilt = ORBIT.tilt + (DIVE.tilt - ORBIT.tilt) * ease + my * 0.04;
  const turn = mx * 0.06 + ease * 0.5;
  camera.position.set(
    target.x + Math.sin(turn) * Math.sin(tilt) * distance,
    target.y - Math.cos(turn) * Math.sin(tilt) * distance,
    target.z + Math.cos(tilt) * distance,
  );
  camera.up.set(0, 0, 1);
  camera.lookAt(target);
  // On a wide screen the country sits right of the words; the shift goes as the camera dives.
  const wide = width / height > 1.1;
  const shift = (wide ? ORBIT.shift : 0) * (1 - ease);
  camera.setViewOffset(width, height, -shift * width, wide ? 0 : height * 0.12 * (1 - ease), width, height);
}

let clock = 0;
let last = performance.now();
const mouse = pointer();
const raycaster = new Raycaster();
const ground = new Plane(new Vector3(0, 0, 1), 0);
const hit = new Vector3();
let screenMouse = new Vector2(9, 9);
addEventListener("pointermove", (event) => {
  screenMouse = new Vector2((event.clientX / innerWidth) * 2 - 1, -((event.clientY / innerHeight) * 2 - 1));
});
let nextJob = 1.2;

function resize(): void {
  const width = host.clientWidth;
  const height = host.clientHeight;
  renderer.setSize(width, height, false);
  camera.aspect = width / height;
  camera.updateProjectionMatrix();
}
resize();
addEventListener("resize", resize);

function frame(now: number): void {
  const dt = Math.min(0.05, (now - last) / 1000);
  last = now;
  clock += dt;
  pointsMaterial.uniforms.uTime!.value = clock;
  pointsMaterial.uniforms.uIntro!.value = Math.min(1, clock / 2.2);
  pointsMaterial.uniforms.uFar!.value = 1 + 1.8 * Math.max(0, 1 - view.dive * 1.6);
  arcMaterial.uniforms.uTime!.value = clock;
  if (clock > nextJob && view.dive < 0.9) {
    sendJob(clock);
    nextJob = clock + 0.35 + next() * 0.9;
  }
  place(host.clientWidth, host.clientHeight, mouse.x, mouse.y);
  const near = Math.max(0, Math.min(1, (view.dive - 0.7) / 0.25));
  body.opacity = near;
  screen.material.opacity = woke ? Math.min(0.9, (clock - wokeAt) * 0.8) : near * 0.08;
  glow.material.uniforms.uOn!.value = woke ? Math.min(0.8, (clock - wokeAt) * 0.5) : 0;
  raycaster.setFromCamera(screenMouse, camera);
  if (raycaster.ray.intersectPlane(ground, hit)) {
    (pointsMaterial.uniforms.uMouse!.value as Vector2).set(hit.x, hit.y);
  }
  renderer.render(scene, camera);
  requestAnimationFrame(frame);
}
requestAnimationFrame(frame);

// The laptop at the end of the dive wakes: its point, and the few around it.
let woke = false;
let wokeAt = 0;
function wakeTheOne(): void {
  if (woke) {
    return;
  }
  woke = true;
  wokeAt = clock;
  for (let i = 0; i < map.count; i++) {
    const d = Math.hypot(map.positions[i * 3]! - bx, map.positions[i * 3 + 1]! - by);
    if (d < 0.05) {
      wakeAt[i] = clock;
    }
  }
  wakeAttribute.needsUpdate = true;
}

smoothScroll();
magneticButtons();
gsap.from(".lab-hero > *", {
  y: 40,
  opacity: 0,
  duration: 1.2,
  ease: "expo.out",
  stagger: 0.09,
  delay: 0.25,
});
if (!reduced) {
  gsap.to(view, {
    dive: 1,
    ease: "none",
    scrollTrigger: { trigger: "#dive", start: "top top", end: "bottom bottom", scrub: 1.2 },
    onUpdate: () => {
      if (view.dive > 0.82) {
        wakeTheOne();
      }
    },
  });
  gsap.to(".lab-hero", {
    opacity: 0,
    y: -60,
    scrollTrigger: { trigger: "#dive", start: "top top", end: "15% top", scrub: true },
  });
  for (const [selector, from, to] of [
    ["#stop-1", "22% top", "48% top"],
    ["#stop-2", "62% top", "100% bottom"],
  ] as const) {
    gsap
      .timeline({ scrollTrigger: { trigger: "#dive", start: from, end: to, scrub: true } })
      .to(selector, { opacity: 1, y: 0, duration: 0.3 })
      .to(
        selector,
        { opacity: selector === "#stop-2" ? 1 : 0, y: selector === "#stop-2" ? 0 : -16, duration: 0.3 },
        0.7,
      );
  }
}
ScrollTrigger.refresh();
