import {
  AdditiveBlending,
  BufferAttribute,
  BufferGeometry,
  Color,
  Group,
  LineSegments,
  Mesh,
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
import { field, random, type FieldMode } from "./india";

/**
 * The light field (web/DESIGN.md "Marketing expression"): thousands of points in India's shape, idle and dim, waking in
 * volt as a pulse travels an arc from a renter's city to one of them. The cursor leans the points toward it and carries a
 * soft light. `calm` is the closing band's: slower, fewer arcs, no lean. It draws only while it is on screen and the tab
 * is visible, and calls `onSlow` if the device can't hold about 30 frames a second, so the caller can show the still frame.
 */
export interface FieldOptions {
  mode: FieldMode;
  /** A fine pointer: the points lean toward it. */
  interactive: boolean;
  /** Fewer points and a lower pixel ratio: a phone or a tablet. */
  lite: boolean;
  onSlow: () => void;
}

const night = themes.dark;
const ARCS = 28;
const SEGMENTS = 40;

const pointsVertex = /* glsl */ `
uniform float uTime;
uniform float uPixel;
uniform float uSize;
uniform float uIntro;
uniform vec2 uMouse;
uniform float uMouseOn;
uniform float uPace;
attribute float aHeat;
attribute float aSeed;
attribute float aWake;
varying float vLight;
varying float vWake;
void main() {
  vec3 p = position;
  vec2 toMouse = uMouse - p.xy;
  float dist = length(toMouse);
  float lean = exp(-dist * dist / 4.0) * uMouseOn;
  p.xy += (toMouse / max(dist, 0.001)) * lean * 0.45;
  p.z += lean * 1.1;
  float since = uTime - aWake;
  float wake = aWake > 0.0 && since > 0.0 ? exp(-since * 0.3) : 0.0;
  float twinkle = 0.5 + 0.5 * sin(uTime * uPace * (0.5 + aSeed * 1.5) + aSeed * 40.0);
  float intro = clamp(uIntro * 1.6 - length(position.xy) / 22.0 - aSeed * 0.25, 0.0, 1.0);
  p.z += (1.0 - intro) * -3.0;
  vLight = (0.3 + aHeat * 0.3 + twinkle * 0.18 + lean * 0.8) * intro;
  vWake = clamp(wake, 0.0, 1.0) * intro;
  vec4 view = modelViewMatrix * vec4(p, 1.0);
  gl_Position = projectionMatrix * view;
  gl_PointSize = uSize * (0.9 + aHeat * 0.4 + vWake * 3.2 + lean * 0.9) * uPixel / -view.z;
}`;

const pointsFragment = /* glsl */ `
uniform vec3 uIdle;
uniform vec3 uVolt;
varying float vLight;
varying float vWake;
void main() {
  float r = length(gl_PointCoord - 0.5);
  float disc = pow(smoothstep(0.5, 0.0, r), 2.4);
  vec3 colour = mix(uIdle, uVolt, vWake);
  float alpha = disc * min(1.4, vLight + vWake * 1.4);
  gl_FragColor = vec4(colour * alpha, alpha);
}`;

const arcsVertex = /* glsl */ `
uniform float uTime;
attribute float aT;
attribute float aStart;
attribute float aDuration;
varying float vGlow;
void main() {
  float head = (uTime - aStart) / aDuration;
  float behind = head - aT;
  float trail = smoothstep(0.42, 0.0, behind) * step(0.0, behind);
  float fade = 1.0 - smoothstep(1.0, 1.5, head);
  float path = step(aT, head) * 0.14;
  vGlow = (trail + path) * fade * step(0.0, head);
  gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
}`;

const arcsFragment = /* glsl */ `
uniform vec3 uVolt;
uniform float uStrength;
varying float vGlow;
void main() {
  float a = vGlow * uStrength;
  gl_FragColor = vec4(uVolt * a, a);
}`;

const glowFragment = /* glsl */ `
uniform vec3 uVolt;
uniform float uOn;
varying vec2 vUv;
void main() {
  float r = length(vUv - 0.5) * 2.0;
  float a = pow(max(0.0, 1.0 - r), 3.0) * 0.16 * uOn;
  gl_FragColor = vec4(uVolt * a, a);
}`;

const glowVertex = /* glsl */ `
varying vec2 vUv;
void main() {
  vUv = uv;
  gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
}`;

/** Frame-rate independent easing toward a target: the share of the gap closed in `dt` seconds. */
const follow = (rate: number, dt: number) => 1 - Math.pow(1 - rate, dt * 60);

export function startField(host: HTMLElement, options: FieldOptions): { stop: () => void } {
  const calm = options.mode === "calm";
  const map = field(options.lite ? 0.44 : 0.3);
  const next = random(calm ? 11 : 3);

  const renderer = new WebGLRenderer({ antialias: false, alpha: true, powerPreference: "high-performance" });
  const pixelRatio = Math.min(window.devicePixelRatio || 1, options.lite ? 1.5 : 1.75);
  renderer.setPixelRatio(pixelRatio);
  renderer.setClearColor(new Color(night.canvas), 0);
  const canvas = renderer.domElement;
  canvas.setAttribute("aria-hidden", "true");
  host.appendChild(canvas);

  const scene = new Scene();
  const camera = new PerspectiveCamera(30, 1, 1, 200);
  const group = new Group();
  scene.add(group);

  const mouse = new Vector2(99, 99);
  const geometry = new BufferGeometry();
  geometry.setAttribute("position", new BufferAttribute(map.positions, 3));
  geometry.setAttribute("aHeat", new BufferAttribute(map.heat, 1));
  geometry.setAttribute("aSeed", new BufferAttribute(map.seeds, 1));
  const wakes = new Float32Array(map.count);
  const wakeAttribute = new BufferAttribute(wakes, 1);
  geometry.setAttribute("aWake", wakeAttribute);
  const pointsMaterial = new ShaderMaterial({
    vertexShader: pointsVertex,
    fragmentShader: pointsFragment,
    transparent: true,
    depthWrite: false,
    blending: AdditiveBlending,
    premultipliedAlpha: true,
    uniforms: {
      uTime: { value: 0 },
      uPixel: { value: 1 },
      uSize: { value: calm ? 9 : 11 },
      uIntro: { value: 0 },
      uMouse: { value: mouse },
      uMouseOn: { value: 0 },
      uPace: { value: calm ? 0.45 : 1 },
      uIdle: { value: new Color(night["ink-muted"]) },
      uVolt: { value: new Color(night.volt) },
    },
  });
  group.add(new Points(geometry, pointsMaterial));

  // The arcs: one draw call. Each arc owns 2 × (SEGMENTS - 1) vertices of a line-segment list and is rewritten in place
  // when a new route starts.
  const perArc = (SEGMENTS - 1) * 2;
  const arcPositions = new Float32Array(ARCS * perArc * 3);
  const arcT = new Float32Array(ARCS * perArc);
  const arcStart = new Float32Array(ARCS * perArc).fill(-99);
  const arcDuration = new Float32Array(ARCS * perArc).fill(1);
  const arcGeometry = new BufferGeometry();
  const arcPositionAttribute = new BufferAttribute(arcPositions, 3);
  const arcStartAttribute = new BufferAttribute(arcStart, 1);
  const arcDurationAttribute = new BufferAttribute(arcDuration, 1);
  arcGeometry.setAttribute("position", arcPositionAttribute);
  arcGeometry.setAttribute("aT", new BufferAttribute(arcT, 1));
  arcGeometry.setAttribute("aStart", arcStartAttribute);
  arcGeometry.setAttribute("aDuration", arcDurationAttribute);
  const arcMaterial = new ShaderMaterial({
    vertexShader: arcsVertex,
    fragmentShader: arcsFragment,
    transparent: true,
    depthWrite: false,
    blending: AdditiveBlending,
    premultipliedAlpha: true,
    uniforms: {
      uTime: { value: 0 },
      uVolt: { value: new Color(night.volt) },
      uStrength: { value: calm ? 0.55 : 0.9 },
    },
  });
  const arcs = new LineSegments(arcGeometry, arcMaterial);
  arcs.frustumCulled = false;
  group.add(arcs);

  // The light that follows the cursor.
  const glowMaterial = new ShaderMaterial({
    vertexShader: glowVertex,
    fragmentShader: glowFragment,
    transparent: true,
    depthWrite: false,
    blending: AdditiveBlending,
    premultipliedAlpha: true,
    uniforms: { uVolt: { value: new Color(night.volt) }, uOn: { value: 0 } },
  });
  const glow = new Mesh(new PlaneGeometry(12, 12), glowMaterial);
  glow.position.z = -0.2;
  group.add(glow);

  // Which laptop each live arc is heading for, and when its pulse lands.
  const routes: Array<{ target: number; lands: number } | null> = Array.from({ length: ARCS }, () => null);
  const hot: number[] = [];
  for (let i = 0; i < map.count; i++) {
    if (map.heat[i]! > 0.25 || next() < 0.18) {
      hot.push(i);
    }
  }

  const point = new Vector3();
  const from = new Vector3();
  const control = new Vector3();
  function launch(slot: number, now: number): void {
    const city = map.cities[Math.floor(next() * map.cities.length)]!;
    let target = hot[Math.floor(next() * hot.length)]!;
    for (let tries = 0; tries < 6; tries++) {
      const tx = map.positions[target * 3]!;
      const ty = map.positions[target * 3 + 1]!;
      if (Math.hypot(tx - city[0], ty - city[1]) > 3) {
        break;
      }
      target = hot[Math.floor(next() * hot.length)]!;
    }
    from.set(city[0], city[1], 0);
    const to = new Vector3(
      map.positions[target * 3],
      map.positions[target * 3 + 1],
      map.positions[target * 3 + 2],
    );
    const lift = from.distanceTo(to) * 0.32;
    control.addVectors(from, to).multiplyScalar(0.5).setZ(lift);
    const duration = calm ? 3 + next() * 1.5 : 1.3 + next() * 1.1;
    const base = slot * perArc;
    const at = (t: number) => {
      const u = 1 - t;
      return point.set(
        u * u * from.x + 2 * u * t * control.x + t * t * to.x,
        u * u * from.y + 2 * u * t * control.y + t * t * to.y,
        u * u * from.z + 2 * u * t * control.z + t * t * to.z,
      );
    };
    for (let s = 0; s < SEGMENTS - 1; s++) {
      for (let end = 0; end < 2; end++) {
        const t = (s + end) / (SEGMENTS - 1);
        const v = base + s * 2 + end;
        at(t).toArray(arcPositions, v * 3);
        arcT[v] = t;
        arcStart[v] = now;
        arcDuration[v] = duration;
      }
    }
    for (const attribute of [arcPositionAttribute, arcStartAttribute, arcDurationAttribute]) {
      attribute.addUpdateRange(base * attribute.itemSize, perArc * attribute.itemSize);
      attribute.needsUpdate = true;
    }
    (arcGeometry.getAttribute("aT") as BufferAttribute).addUpdateRange(base, perArc);
    arcGeometry.getAttribute("aT").needsUpdate = true;
    routes[slot] = { target, lands: now + duration };
  }

  // Layout: the map on the right of the headline on a wide screen, behind it and quieter on a narrow one.
  let width = 1;
  let height = 1;
  function layout(): void {
    width = Math.max(1, host.clientWidth);
    height = Math.max(1, host.clientHeight);
    renderer.setSize(width, height, false);
    camera.aspect = width / height;
    const wide = camera.aspect > 1.15;
    const fitHeight = calm ? 26 : wide ? 33 : 36;
    camera.position.set(0, 0, fitHeight / 2 / Math.tan((camera.fov * Math.PI) / 360));
    camera.updateProjectionMatrix();
    const visibleWidth = fitHeight * camera.aspect;
    group.position.x = calm ? 0 : wide ? visibleWidth * 0.24 : 0;
    group.position.y = calm ? -2 : wide ? -0.5 : -1.5;
    pointsMaterial.uniforms.uPixel!.value = height * pixelRatio * 0.05;
  }
  layout();
  const resize = new ResizeObserver(layout);
  resize.observe(host);

  // The pointer, in the viewport's -1..1, eased; and where it meets the map's plane.
  const pointer = new Vector2(0, 0);
  const eased = new Vector2(0, 0);
  let pointerOn = 0;
  let pointerTarget = 0;
  const raycaster = new Raycaster();
  const plane = new Plane(new Vector3(0, 0, 1), 0);
  const local = new Plane();
  const hit = new Vector3();
  const onMove = (event: PointerEvent) => {
    const rect = canvas.getBoundingClientRect();
    pointer.set(
      ((event.clientX - rect.left) / rect.width) * 2 - 1,
      -((event.clientY - rect.top) / rect.height) * 2 + 1,
    );
    pointerTarget = event.clientY >= rect.top && event.clientY <= rect.bottom ? 1 : 0;
  };
  const onLeave = () => {
    pointerTarget = 0;
  };
  if (options.interactive && !calm) {
    window.addEventListener("pointermove", onMove, { passive: true });
    document.documentElement.addEventListener("pointerleave", onLeave);
  }

  // Draw only while it can be seen.
  let onScreen = false;
  let running = false;
  let frame = 0;
  let last = 0;
  let time = 0;
  let spawnAt = 0;
  const startedAt = performance.now();
  const samples: number[] = [];

  function tick(now: number): void {
    frame = requestAnimationFrame(tick);
    const dt = Math.min(0.05, last ? (now - last) / 1000 : 1 / 60);
    if (last && now - startedAt > 1200 && samples.length < 90) {
      samples.push(now - last);
      if (samples.length === 90) {
        const median = [...samples].sort((a, b) => a - b)[45]!;
        if (median > 28) {
          options.onSlow();
          return;
        }
      }
    }
    last = now;
    time += dt;

    const uniforms = pointsMaterial.uniforms;
    uniforms.uTime!.value = time;
    uniforms.uIntro!.value = Math.min(1, time / (calm ? 2.4 : 1.8));
    arcMaterial.uniforms.uTime!.value = time;

    eased.lerp(pointer, follow(0.08, dt));
    pointerOn += (pointerTarget - pointerOn) * follow(0.06, dt);
    const sway = calm ? 0.04 : 0.1;
    group.rotation.x = -0.52 + eased.y * sway * 0.6 + Math.sin(time * 0.15) * 0.015;
    group.rotation.y = eased.x * sway + Math.sin(time * 0.11) * 0.02;
    group.rotation.z = -0.06 + (calm ? Math.sin(time * 0.05) * 0.03 : 0);
    group.updateMatrixWorld();
    if (options.interactive && !calm) {
      raycaster.setFromCamera(eased, camera);
      local.copy(plane).applyMatrix4(group.matrixWorld);
      if (raycaster.ray.intersectPlane(local, hit)) {
        group.worldToLocal(hit);
        mouse.set(hit.x, hit.y);
        glow.position.set(hit.x, hit.y, -0.2);
      }
      uniforms.uMouseOn!.value = pointerOn;
      glowMaterial.uniforms.uOn!.value = pointerOn;
    }

    if (time > spawnAt && time > (calm ? 1.2 : 0.8)) {
      const slot = routes.findIndex((route) => route === null);
      if (slot >= 0) {
        launch(slot, time);
      }
      spawnAt = time + (calm ? 0.9 + next() * 0.9 : 0.12 + next() * 0.3);
    }
    routes.forEach((route, slot) => {
      if (route && time >= route.lands) {
        wakes[route.target] = time;
        wakeAttribute.addUpdateRange(route.target, 1);
        wakeAttribute.needsUpdate = true;
        routes[slot] = null;
      }
    });
    renderer.render(scene, camera);
  }

  function update(): void {
    const should = onScreen && document.visibilityState === "visible";
    if (should && !running) {
      running = true;
      last = 0;
      frame = requestAnimationFrame(tick);
    } else if (!should && running) {
      running = false;
      cancelAnimationFrame(frame);
    }
  }
  const seen = new IntersectionObserver(([entry]) => {
    onScreen = Boolean(entry?.isIntersecting);
    update();
  });
  seen.observe(host);
  document.addEventListener("visibilitychange", update);

  requestAnimationFrame(() => host.setAttribute("data-ready", ""));

  return {
    stop() {
      running = false;
      cancelAnimationFrame(frame);
      seen.disconnect();
      resize.disconnect();
      document.removeEventListener("visibilitychange", update);
      window.removeEventListener("pointermove", onMove);
      document.documentElement.removeEventListener("pointerleave", onLeave);
      geometry.dispose();
      arcGeometry.dispose();
      pointsMaterial.dispose();
      arcMaterial.dispose();
      glowMaterial.dispose();
      renderer.dispose();
      renderer.forceContextLoss();
      canvas.remove();
    },
  };
}
