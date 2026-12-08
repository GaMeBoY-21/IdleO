import { Color, PerspectiveCamera, Scene, WebGLRenderer } from "three";
import { themes } from "@/design/tokens";
import { buildGlobe } from "./globe";
import type { FieldMode } from "./india";
import { RADIUS } from "./world";

/**
 * The Rent and Earn pages' light field (web/DESIGN.md "Marketing expression"): Earth at night, turning slowly, laptops waking
 * in volt across it as jobs reach them. `calm` is the closing band's: slower, and fewer jobs. It draws only while it is on
 * screen and the tab is visible, and calls `onSlow` if the device can't hold about 30 frames a second, so the caller can
 * show the still frame.
 */
export interface FieldOptions {
  mode: FieldMode;
  /** A fine pointer: the globe leans a little toward it. */
  interactive: boolean;
  /** Fewer points and a lower pixel ratio: a phone or a tablet. */
  lite: boolean;
  onSlow: () => void;
}

export function startField(host: HTMLElement, options: FieldOptions): { stop: () => void } {
  const calm = options.mode === "calm";
  const renderer = new WebGLRenderer({ antialias: false, alpha: true, powerPreference: "high-performance" });
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, options.lite ? 1.5 : 1.75));
  renderer.setClearColor(new Color(themes.dark.canvas), 0);
  const canvas = renderer.domElement;
  canvas.setAttribute("aria-hidden", "true");
  host.appendChild(canvas);
  const scene = new Scene();
  const camera = new PerspectiveCamera(30, 1, 1, 1000);
  const globe = buildGlobe(options.lite, renderer.getPixelRatio());
  scene.add(globe.group);

  // Layout: beside the headline on a wide screen, above it on a narrow one: never behind the words.
  let scale = 1;
  function layout(): void {
    const width = Math.max(1, host.clientWidth);
    const height = Math.max(1, host.clientHeight);
    renderer.setSize(width, height, false);
    camera.aspect = width / height;
    const tan = Math.tan((camera.fov * Math.PI) / 360);
    const wide = camera.aspect > 1.15;
    // The share of the height its diameter takes; past 1, its edges leave the frame.
    const share = calm ? 1.25 : wide ? 0.88 : Math.min(0.44, 0.88 * camera.aspect);
    const distance = RADIUS / Math.sin(Math.atan(share * tan));
    camera.position.set(0, 0, distance - RADIUS);
    camera.setViewOffset(
      width,
      height,
      calm ? 0 : wide ? -width * 0.25 : 0,
      calm ? -height * 0.3 : wide ? 0 : height * 0.2,
      width,
      height,
    );
    camera.updateProjectionMatrix();
    scale = (height * renderer.getPixelRatio()) / (2 * tan);
  }
  layout();
  const resize = new ResizeObserver(layout);
  resize.observe(host);

  const pointer = { x: 0, tx: 0 };
  const onMove = (event: PointerEvent) => {
    pointer.tx = (event.clientX / innerWidth) * 2 - 1;
  };
  if (options.interactive && !calm) {
    addEventListener("pointermove", onMove, { passive: true });
  }

  let onScreen = false;
  let running = false;
  let frame = 0;
  let last = 0;
  let clock = 0;
  let nextJob = 0.8;
  const samples: number[] = [];
  function tick(now: number): void {
    frame = requestAnimationFrame(tick);
    const elapsed = last ? now - last : 16;
    last = now;
    if (clock > 1.2 && samples.length < 90) {
      samples.push(elapsed);
      if (samples.length === 90 && [...samples].sort((a, b) => a - b)[45]! > 28) {
        options.onSlow();
        return;
      }
    }
    clock += Math.min(0.05, elapsed / 1000);
    pointer.x += (pointer.tx - pointer.x) * 0.05;
    // A turn in about two and a half minutes, from India westward.
    globe.turn(clock * (calm ? 0.025 : 0.042) + pointer.x * 0.12);
    globe.update(clock, Math.min(1, clock / 1.8), calm ? 0.8 : 1, scale, camera);
    while (clock > nextJob) {
      globe.send(clock);
      nextJob += calm ? 0.9 + Math.random() * 0.9 : 0.12 + Math.random() * 0.3;
    }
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
  // The browser took the GPU away (a tab long in the background): the still frame, which needs none.
  canvas.addEventListener("webglcontextlost", options.onSlow, { once: true });
  requestAnimationFrame(() => host.setAttribute("data-ready", ""));

  return {
    stop() {
      canvas.removeEventListener("webglcontextlost", options.onSlow);
      running = false;
      cancelAnimationFrame(frame);
      seen.disconnect();
      resize.disconnect();
      document.removeEventListener("visibilitychange", update);
      removeEventListener("pointermove", onMove);
      globe.dispose();
      renderer.dispose();
      renderer.forceContextLoss();
      canvas.remove();
    },
  };
}
