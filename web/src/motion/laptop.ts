import {
  AdditiveBlending,
  BoxGeometry,
  CircleGeometry,
  CanvasTexture,
  Color,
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
  PlaneGeometry,
  PointLight,
  SpotLight,
  SRGBColorSpace,
} from "three";
import { RoundedBoxGeometry } from "three/addons/geometries/RoundedBoxGeometry.js";
import { themes } from "@/design/tokens";

/**
 * A host's gaming laptop, built in code (web/DESIGN.md "Marketing expression"; no model file): its shell, keys, touchpad
 * and vents, a lid hinged at the back with the lit i on it, a screen streaming an example job's log, and inside it the
 * five sealed layers a job runs in, which separate when asked. Its own lights: a volt rim from behind and the GPU's glow
 * from inside. Lying on the map's plane: x east, y north, z up; the lid hinges toward the north.
 */
const night = themes.dark;
const volt = new Color(night.volt);

const W = 3.6;
const D = 2.5;
const BASE = 0.17;
const LID = 0.08;

/** What the journey sets each frame: how far the lid is open, how awake the GPU is, how far apart the layers are. */
export interface LaptopState {
  open: number;
  wake: number;
  apart: number;
  /** Which of the five layers is in focus while they're apart, 0 to 4, or -1 for none. */
  focus: number;
}

/** The example job's log, as the screen streams it once the GPU is awake. */
const LOG = [
  "idleo-agent  ·  lease renewed (2 min)",
  "sandbox  ·  sealed linux space up",
  "egress  ·  internet only, home network blocked",
  "container  ·  non-root, read-only root",
  "gpu  ·  RTX 4060 Laptop  ·  8 GB  ·  61 °C",
  "epoch 1/3  step 120  loss 0.912",
  "epoch 1/3  step 240  loss 0.704",
  "epoch 2/3  step 360  loss 0.561",
  "epoch 2/3  step 480  loss 0.488",
  "epoch 3/3  step 600  loss 0.431",
  "checkpoint  ·  encrypted scratch disk",
  "epoch 3/3  step 720  loss 0.402",
];

/** The five layers, from the GPU up: their names in the page are the sandbox section's. */
const LAYERS = [
  { colour: night.volt, size: [1.3, 0.05, 0.9], glass: false },
  { colour: night["ink-muted"], size: [3.1, 0.02, 2.1], glass: true },
  { colour: night.volt, size: [2.5, 0.02, 1.6], glass: true },
  { colour: night["ink-subtle"], size: [3.4, 0.02, 2.3], glass: true },
  { colour: night.volt, size: [1.6, 0.06, 1.0], glass: false },
] as const;

export function buildLaptop(): { group: Group; update: (state: LaptopState, clock: number) => void } {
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
  const vents = new MeshBasicMaterial({ color: volt, transparent: true, opacity: 0.25 });

  // Modelled y-up, then turned to lie on the map (z up).
  const group = new Group();
  const model = new Group();
  model.rotation.x = Math.PI / 2;
  group.add(model);

  const base = new Group();
  model.add(base);
  const baseShell = new Mesh(new RoundedBoxGeometry(W, BASE, D, 4, 0.06), shell);
  baseShell.position.y = BASE / 2;
  base.add(baseShell);

  const KEY = 0.19;
  const cols = 15;
  const rows = 6;
  const deck = new Group();
  base.add(deck);
  const keys = new InstancedMesh(new RoundedBoxGeometry(KEY, 0.04, KEY, 2, 0.025), matte, cols * rows - 6);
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
  const underglow = new Mesh(
    new PlaneGeometry(cols * (KEY + 0.032), rows * (KEY + 0.032)),
    new MeshBasicMaterial({ color: volt, transparent: true, opacity: 0, blending: AdditiveBlending }),
  );
  underglow.rotation.x = -Math.PI / 2;
  underglow.position.set(0, BASE + 0.002, -0.95 + ((rows - 1) * (KEY + 0.032)) / 2);
  const pad = new Mesh(
    new RoundedBoxGeometry(1.2, 0.01, 0.62, 2, 0.04),
    new MeshStandardMaterial({ color: new Color(night["surface-2"]), roughness: 0.45, metalness: 0.4 }),
  );
  pad.position.set(0, BASE + 0.003, 0.78);
  deck.add(keys, space, underglow, pad);
  const vent = new Mesh(new BoxGeometry(W * 0.7, 0.02, 0.02), vents);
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
  // The mark on the lid's back: the lit i, its stem in ink and its dot in volt, upright when the lid is open.
  const mark = new Group();
  const stem = new Mesh(
    new PlaneGeometry(0.07, 0.24),
    new MeshBasicMaterial({ color: night.ink, transparent: true, opacity: 0.8 }),
  );
  stem.position.z = -0.03;
  const dot = new Mesh(
    new CircleGeometry(0.05, 32),
    new MeshBasicMaterial({ color: volt, transparent: true, opacity: 0.4 }),
  );
  dot.position.z = 0.16;
  mark.add(stem, dot);
  for (const part of [stem, dot]) {
    part.rotation.x = -Math.PI / 2;
  }
  mark.position.set(0, LID + 0.001, (D - 0.04) / 2);
  lid.add(mark);

  // The screen: the example job's log on a canvas, a line arriving every half second once awake.
  const paint = document.createElement("canvas");
  paint.width = 1024;
  paint.height = 640;
  const ink = paint.getContext("2d")!;
  const texture = new CanvasTexture(paint);
  texture.colorSpace = SRGBColorSpace;
  let shownLines = 0;
  let drawnFor = "";
  function drawScreen(on: number): void {
    const key = `${shownLines}:${on.toFixed(2)}`;
    if (key === drawnFor) {
      return;
    }
    drawnFor = key;
    ink.fillStyle = night.canvas;
    ink.fillRect(0, 0, paint.width, paint.height);
    ink.globalAlpha = on;
    ink.fillStyle = night["surface-2"];
    ink.fillRect(0, 0, paint.width, 68);
    ink.fillStyle = night.volt;
    ink.beginPath();
    ink.arc(40, 34, 9, 0, Math.PI * 2);
    ink.fill();
    ink.fillStyle = night.ink;
    ink.font = "600 26px Inter, sans-serif";
    ink.fillText("Fine-tune a model  ·  running", 64, 43);
    ink.fillStyle = night["ink-subtle"];
    ink.font = "22px Inter, sans-serif";
    ink.fillText("Example", 900, 43);
    ink.font = "23px 'JetBrains Mono', ui-monospace, monospace";
    const first = Math.max(0, shownLines - 10);
    for (let i = first; i < shownLines; i++) {
      const line = LOG[i % LOG.length]!;
      ink.fillStyle =
        i === shownLines - 1
          ? night.volt
          : line.startsWith("epoch")
            ? night["ink-muted"]
            : night["ink-subtle"];
      ink.fillText(line, 40, 122 + (i - first) * 48);
    }
    ink.globalAlpha = 1;
    texture.needsUpdate = true;
  }
  drawScreen(0);
  const screen = new Mesh(
    new PlaneGeometry(W - 0.32, D - 0.44),
    new MeshBasicMaterial({ map: texture, toneMapped: false }),
  );
  screen.rotation.x = Math.PI / 2;
  screen.position.set(0, -0.001, (D - 0.04) / 2 + 0.04);
  const bezel = new Mesh(new PlaneGeometry(W - 0.12, D - 0.2), new MeshBasicMaterial({ color: night.scrim }));
  bezel.rotation.x = Math.PI / 2;
  bezel.position.set(0, -0.0005, (D - 0.04) / 2);
  lid.add(bezel, screen);

  // The sealed layers, inside the base until they separate.
  const layers = LAYERS.map((layer) => {
    const [w, h, d] = layer.size;
    const slab = new Mesh(
      new RoundedBoxGeometry(w, h, d, 2, Math.min(h / 2, 0.02)),
      new MeshPhysicalMaterial({
        color: new Color(night["surface-2"]),
        metalness: 0.1,
        roughness: 0.15,
        transmission: layer.glass ? 0.6 : 0,
        transparent: true,
        opacity: 0,
        emissive: new Color(layer.colour),
        emissiveIntensity: layer.glass ? 0.06 : 0.9,
      }),
    );
    const edges = new LineSegments(
      new EdgesGeometry(slab.geometry),
      new LineBasicMaterial({ color: new Color(layer.colour), transparent: true, opacity: 0 }),
    );
    const holder = new Group();
    holder.add(slab, edges);
    holder.position.y = BASE * 0.5;
    base.add(holder);
    return { holder, slab, edges };
  });

  // Its own light.
  // Bounded, not falling off with distance: the laptop is drawn at any scale, and a physical falloff would scale with it.
  const rim = new SpotLight(volt, 0, 0, 0.5, 0.8, 0);
  rim.position.set(2, 3.5, -6);
  rim.target = base;
  const gpu = new PointLight(volt, 0, 0, 0);
  gpu.position.set(0, 0.4, 0);
  model.add(rim, gpu);

  let lineAt = 0;
  function update(state: LaptopState, clock: number): void {
    hinge.rotation.x = -state.open * 1.95;
    const wake = state.wake;
    underglow.material.opacity = wake * (0.28 + Math.sin(clock * 2.2) * 0.05) * (1 - state.apart);
    vents.opacity = 0.25 + wake * 0.75;
    rim.intensity = 1.2 * (0.35 + wake * 0.65);
    gpu.intensity = wake * (0.35 + Math.sin(clock * 3) * 0.05);
    dot.material.opacity = 0.4 + wake * 0.6;
    if (wake > 0.5 && clock - lineAt > 0.5) {
      shownLines++;
      lineAt = clock;
    }
    drawScreen(Math.min(1, wake * 1.4));
    // Apart: the keys lift away, the shell drops, and the layers rise into a stack, the one in focus brightest.
    baseShell.position.y = BASE / 2 - state.apart * 0.9;
    deck.position.y = state.apart * 2.9;
    layers.forEach(({ holder, slab, edges }, i) => {
      const t = Math.max(0, Math.min(1, state.apart * 1.6 - i * 0.12));
      holder.position.y = BASE * 0.5 + t * (0.2 + i * 0.46);
      const lit = state.focus < 0 || Math.round(state.focus) === i ? 1 : 0.35;
      slab.material.opacity = t * 0.85 * (0.4 + lit * 0.6);
      edges.material.opacity = t * lit;
    });
  }
  return { group, update };
}
