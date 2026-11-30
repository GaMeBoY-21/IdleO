import {
  ACESFilmicToneMapping,
  AdditiveBlending,
  BoxGeometry,
  CanvasTexture,
  Color,
  DirectionalLight,
  EdgesGeometry,
  Group,
  InstancedMesh,
  LineBasicMaterial,
  LineSegments,
  Mesh,
  MeshBasicMaterial,
  MeshPhysicalMaterial,
  MeshStandardMaterial,
  Object3D,
  PerspectiveCamera,
  PlaneGeometry,
  PMREMGenerator,
  PointLight,
  Scene,
  SpotLight,
  SRGBColorSpace,
  TorusGeometry,
  WebGLRenderer,
} from "three";
import { RoundedBoxGeometry } from "three/addons/geometries/RoundedBoxGeometry.js";
import { RoomEnvironment } from "three/addons/environments/RoomEnvironment.js";
import { themes } from "@/design/tokens";
import { gsap, magneticButtons, pointer, reduced, ScrollTrigger, smoothScroll } from "./feel";

/**
 * Direction B, "The laptop": a gaming laptop built in code (no model files), lit in a studio made in code too
 * (RoomEnvironment). On scroll its lid opens, the screen and the GPU wake, and the machine separates into the sealed
 * layers a job runs inside.
 */
const night = themes.dark;
const volt = new Color(night.volt);

const host = document.querySelector<HTMLElement>(".lab-stage")!;
const renderer = new WebGLRenderer({ antialias: true, powerPreference: "high-performance" });
renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
renderer.toneMapping = ACESFilmicToneMapping;
renderer.toneMappingExposure = 1.05;
renderer.outputColorSpace = SRGBColorSpace;
renderer.setClearColor(new Color(night.canvas));
host.appendChild(renderer.domElement);

const scene = new Scene();
const pmrem = new PMREMGenerator(renderer);
scene.environment = pmrem.fromScene(new RoomEnvironment(), 0.04).texture;
scene.environmentIntensity = 0.32;
const camera = new PerspectiveCamera(28, 1, 0.1, 100);

// The machine.
const W = 3.6;
const D = 2.5;
const BASE = 0.17;
const LID = 0.08;
const shell = new MeshPhysicalMaterial({
  color: new Color(night["surface-3"]),
  metalness: 0.75,
  roughness: 0.3,
  clearcoat: 0.5,
  clearcoatRoughness: 0.2,
});
const matte = new MeshStandardMaterial({
  color: new Color(night["surface-1"]),
  metalness: 0.2,
  roughness: 0.65,
});
const glowLine = new MeshBasicMaterial({ color: volt, transparent: true, opacity: 0.25 });

const laptop = new Group();
scene.add(laptop);

const base = new Group();
laptop.add(base);
const baseShell = new Mesh(new RoundedBoxGeometry(W, BASE, D, 4, 0.06), shell);
baseShell.position.y = BASE / 2;
base.add(baseShell);

// Keys: a grid of caps, with light under them that rises when the GPU wakes.
const KEY = 0.19;
const keyGeometry = new RoundedBoxGeometry(KEY, 0.04, KEY, 2, 0.025);
const cols = 15;
const rows = 6;
const keys = new InstancedMesh(keyGeometry, matte, cols * rows - 6);
const dummy = new Object3D();
let k = 0;
for (let r = 0; r < rows; r++) {
  for (let c = 0; c < cols; c++) {
    if (r === rows - 1 && c > 4 && c < 11) {
      continue;
    }
    dummy.position.set((c - (cols - 1) / 2) * (KEY + 0.032), BASE + 0.02, -0.95 + r * (KEY + 0.032));
    dummy.updateMatrix();
    keys.setMatrixAt(k++, dummy.matrix);
  }
}
const space = new Mesh(new RoundedBoxGeometry(KEY * 6 + 0.032 * 5, 0.04, KEY, 2, 0.025), matte);
space.position.set(0, BASE + 0.02, -0.95 + (rows - 1) * (KEY + 0.032));
base.add(keys, space);
const underglow = new Mesh(
  new PlaneGeometry(cols * (KEY + 0.032), rows * (KEY + 0.032)),
  new MeshBasicMaterial({ color: volt, transparent: true, opacity: 0, blending: AdditiveBlending }),
);
underglow.rotation.x = -Math.PI / 2;
underglow.position.set(0, BASE + 0.002, -0.95 + ((rows - 1) * (KEY + 0.032)) / 2);
base.add(underglow);
const pad = new Mesh(
  new RoundedBoxGeometry(1.2, 0.01, 0.62, 2, 0.04),
  new MeshStandardMaterial({ color: night["surface-2"], roughness: 0.45, metalness: 0.4 }),
);
pad.position.set(0, BASE + 0.003, 0.78);
base.add(pad);
// The vents at the back, lit in volt: a gaming laptop.
const vent = new Mesh(new BoxGeometry(W * 0.7, 0.02, 0.02), glowLine);
vent.position.set(0, BASE * 0.45, -D / 2 - 0.002);
base.add(vent);

// The lid, hinged at the back edge.
const hinge = new Group();
hinge.position.set(0, BASE, -D / 2 + 0.04);
base.add(hinge);
const lid = new Group();
hinge.add(lid);
const lidShell = new Mesh(new RoundedBoxGeometry(W, LID, D - 0.04, 4, 0.04), shell);
lidShell.position.set(0, LID / 2, (D - 0.04) / 2);
lid.add(lidShell);
// The mark on the lid's back: a ring with a small gap, the dormant point's halo.
const ring = new Mesh(
  new TorusGeometry(0.22, 0.014, 12, 64, Math.PI * 1.8),
  new MeshBasicMaterial({ color: volt, transparent: true, opacity: 0.35 }),
);
ring.rotation.set(Math.PI / 2, 0, Math.PI * 0.6);
ring.position.set(0, LID + 0.001, (D - 0.04) / 2);
lid.add(ring);

// The screen: a terminal drawn on a canvas, lines arriving once it wakes.
const paint = document.createElement("canvas");
paint.width = 1024;
paint.height = 640;
const ink = paint.getContext("2d")!;
const screenTexture = new CanvasTexture(paint);
screenTexture.colorSpace = SRGBColorSpace;
const LINES = [
  "idleo-agent 3.4.1  ·  lease renewed (2 min)",
  "sandbox: sealed linux space up  ·  egress: internet only",
  "container: fine-tune-simulated  ·  non-root, read-only",
  "gpu: RTX 4060 laptop  ·  8 GB  ·  63 °C",
  "epoch 1/3  step 120  loss 0.912",
  "epoch 1/3  step 240  loss 0.704",
  "epoch 2/3  step 360  loss 0.561",
  "epoch 2/3  step 480  loss 0.488",
  "epoch 3/3  step 600  loss 0.431",
  "checkpoint written  ·  encrypted scratch disk",
];
let shown = 0;
function drawScreen(on: number): void {
  ink.fillStyle = night.canvas;
  ink.fillRect(0, 0, paint.width, paint.height);
  ink.globalAlpha = on;
  ink.fillStyle = night["surface-2"];
  ink.fillRect(0, 0, paint.width, 64);
  ink.fillStyle = night.volt;
  ink.beginPath();
  ink.arc(40, 32, 9, 0, Math.PI * 2);
  ink.fill();
  ink.fillStyle = night.ink;
  ink.font = "600 26px Inter, sans-serif";
  ink.fillText("idleo · hosting · Example", 64, 41);
  ink.font = "24px 'JetBrains Mono', ui-monospace, monospace";
  for (let i = 0; i < shown; i++) {
    const line = LINES[i]!;
    ink.fillStyle = line.startsWith("epoch")
      ? night["ink-muted"]
      : i === shown - 1
        ? night.volt
        : night["ink-subtle"];
    ink.fillText(line, 40, 120 + i * 48);
  }
  ink.globalAlpha = 1;
  screenTexture.needsUpdate = true;
}
drawScreen(0);
const screenMaterial = new MeshBasicMaterial({ map: screenTexture, toneMapped: false });
const screen = new Mesh(new PlaneGeometry(W - 0.32, D - 0.44), screenMaterial);
screen.rotation.x = Math.PI / 2;
screen.position.set(0, -0.001, (D - 0.04) / 2 + 0.04);
lid.add(screen);
const bezel = new Mesh(new PlaneGeometry(W - 0.12, D - 0.2), new MeshBasicMaterial({ color: night.scrim }));
bezel.rotation.x = Math.PI / 2;
bezel.position.set(0, -0.0005, (D - 0.04) / 2);
lid.add(bezel);

// The sealed layers, hidden in the base until the machine separates.
const LAYERS = [
  { name: "GPU", colour: night.volt, size: [1.3, 0.05, 0.9] },
  { name: "Sealed Linux space", colour: night["ink-muted"], size: [3.1, 0.02, 2.1] },
  { name: "Container", colour: night.volt, size: [2.5, 0.02, 1.6] },
  { name: "Firewall", colour: night["ink-subtle"], size: [3.4, 0.02, 2.3] },
  { name: "Encrypted scratch disk", colour: night.volt, size: [1.6, 0.06, 1.0] },
] as const;
const layers = LAYERS.map((layer, i) => {
  const [w, h, d] = layer.size;
  const group = new Group();
  const slab = new Mesh(
    new RoundedBoxGeometry(w, h, d, 2, Math.min(h / 2, 0.02)),
    new MeshPhysicalMaterial({
      color: new Color(night["surface-2"]),
      metalness: 0.1,
      roughness: 0.15,
      transmission: i === 0 || i === 4 ? 0 : 0.6,
      transparent: true,
      opacity: 0,
      emissive: new Color(layer.colour),
      emissiveIntensity: i === 0 ? 0.9 : 0.06,
    }),
  );
  const edges = new LineSegments(
    new EdgesGeometry(slab.geometry),
    new LineBasicMaterial({ color: new Color(layer.colour), transparent: true, opacity: 0 }),
  );
  group.add(slab, edges);
  group.position.y = BASE * 0.5;
  base.add(group);
  return { group, slab, edges };
});

const shadowPaint = document.createElement("canvas");
shadowPaint.width = shadowPaint.height = 256;
const sp = shadowPaint.getContext("2d")!;
const sg = sp.createRadialGradient(128, 128, 10, 128, 128, 128);
sg.addColorStop(0, `${night.scrim}d9`);
sg.addColorStop(1, `${night.scrim}00`);
sp.fillStyle = sg;
sp.fillRect(0, 0, 256, 256);
const contact = new Mesh(
  new PlaneGeometry(W * 1.6, D * 1.6),
  new MeshBasicMaterial({ map: new CanvasTexture(shadowPaint), transparent: true, depthWrite: false }),
);
contact.rotation.x = -Math.PI / 2;
contact.position.y = 0.001;
laptop.add(contact);

// Light: a key from the front left, a cool fill, a volt rim from behind, and the GPU's own glow from inside.
const key = new DirectionalLight(0xffffff, 1.6);
key.position.set(-4, 6, 5);
scene.add(key);
const rim = new SpotLight(volt, 0, 18, 0.5, 0.8);
rim.position.set(2, 3.5, -6);
rim.target = laptop;
scene.add(rim);
const gpuLight = new PointLight(volt, 0, 4, 1.6);
gpuLight.position.set(0, 0.4, 0);
laptop.add(gpuLight);

const state = { open: 0.04, wake: 0, apart: 0 };

function resize(): void {
  const width = host.clientWidth;
  const height = host.clientHeight;
  renderer.setSize(width, height, false);
  camera.aspect = width / height;
  camera.updateProjectionMatrix();
}
resize();
addEventListener("resize", resize);

const mouse = pointer();
let clock = 0;
let last = performance.now();
let lineAt = 0;
function frame(now: number): void {
  const dt = Math.min(0.05, (now - last) / 1000);
  last = now;
  clock += dt;
  const wide = host.clientWidth / host.clientHeight > 1.1;
  // The machine sits right of the words on a wide screen, and comes to the middle as it separates.
  const side = wide ? 2.45 * (1 - state.apart * 0.8) : 0;
  laptop.position.set(side, Math.sin(clock * 0.8) * 0.03 + state.apart * 0.4, 0);
  laptop.rotation.y = -0.55 + mouse.x * 0.18 + state.apart * 0.35;
  laptop.rotation.x = mouse.y * 0.05;
  hinge.rotation.x = -state.open * 1.95;
  camera.position.set(1.2 + side * 0.4, 3.4 + state.apart * 2.4, 8.6 + state.apart * 3.2);
  camera.lookAt(side * 0.55, 0.55 + state.apart * 1.4, 0);

  const wake = state.wake;
  underglow.material.opacity = wake * (0.28 + Math.sin(clock * 2.2) * 0.05);
  glowLine.opacity = 0.25 + wake * 0.75;
  rim.intensity = 22 * (0.35 + wake * 0.65);
  gpuLight.intensity = wake * (5 + Math.sin(clock * 3) * 0.6) * (1 - state.apart * 0.5);
  ring.material.opacity = 0.35 + wake * 0.5;
  if (wake > 0.5 && clock - lineAt > 0.55 && shown < LINES.length) {
    shown++;
    lineAt = clock;
  }
  drawScreen(Math.min(1, wake * 1.4));

  // Apart: the lid and keys lift away; the layers rise into a stack, each named in its own colour.
  baseShell.position.y = BASE / 2 - state.apart * 0.9;
  keys.position.y = state.apart * 2.9;
  space.position.y = BASE + 0.02 + state.apart * 2.9;
  pad.position.y = BASE + 0.003 + state.apart * 2.9;
  underglow.position.y = BASE + 0.002 + state.apart * 2.9;
  layers.forEach(({ group, slab, edges }, i) => {
    const t = Math.max(0, Math.min(1, state.apart * 1.6 - i * 0.12));
    group.position.y = BASE * 0.5 + t * (0.2 + i * 0.46);
    slab.material.opacity = t * 0.85;
    edges.material.opacity = t;
  });
  renderer.render(scene, camera);
  requestAnimationFrame(frame);
}
requestAnimationFrame(frame);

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
gsap.from(laptop.rotation, { y: -1.4, duration: 2.2, ease: "expo.out" });
if (!reduced) {
  const tl = gsap.timeline({
    scrollTrigger: { trigger: "#dive", start: "top top", end: "bottom bottom", scrub: 1.2 },
  });
  tl.to(state, { open: 1, duration: 0.35, ease: "power2.inOut" })
    .to(state, { wake: 1, duration: 0.15, ease: "power1.out" }, 0.25)
    .to(state, { apart: 1, duration: 0.5, ease: "power2.inOut" }, 0.5);
  gsap.to(".lab-hero", {
    opacity: 0,
    y: -60,
    scrollTrigger: { trigger: "#dive", start: "top top", end: "15% top", scrub: true },
  });
  for (const [selector, from, to, keep] of [
    ["#stop-1", "18% top", "52% top", false],
    ["#stop-2", "60% top", "100% bottom", true],
  ] as const) {
    gsap
      .timeline({ scrollTrigger: { trigger: "#dive", start: from, end: to, scrub: true } })
      .to(selector, { opacity: 1, y: 0, duration: 0.3 })
      .to(selector, { opacity: keep ? 1 : 0, y: keep ? 0 : -16, duration: 0.3 }, 0.7);
  }
}
ScrollTrigger.refresh();
