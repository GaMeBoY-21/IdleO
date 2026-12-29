import { arc, cities, lights, random, TIP, turned } from "./world";

/**
 * The home page's planet, drawn (ADR 0086): one small WebGL program, the world's lights as points and a few jobs crossing
 * as arcs, over the dark disc the page paints itself (`.planet`, site.css). It moves only while planet.ts says it's seen, at
 * 30 frames a second, and comes to rest 20 seconds after the pointer last moved. A device that can't keep up keeps the frame
 * it has.
 */
export type ToPlanet =
  | { canvas: OffscreenCanvas; cool: string; warm: string; volt: string }
  | { side: number; point: number }
  | { seen: boolean }
  | { moved: true };
/** "drawn": there's a first frame to show. "gone": no GPU to draw with, or it was taken away. */
export type FromPlanet = "drawn" | "gone";

const page = self as unknown as {
  postMessage(message: FromPlanet): void;
  onmessage: ((event: MessageEvent<ToPlanet>) => void) | null;
};

const FRAME_MS = 1000 / 30;
const REST_MS = 20_000;
/** Radians a second: a turn in four minutes. */
const SPIN = 0.026;
const ARCS = 7;
const STEPS = 40;
/** How long an arc takes to cross, and to fade once it's there, in seconds. */
const FLIGHT = 1.6;
const FADE = 3.4;
/** How much wider the canvas is than the planet (site.css, planet.ts). */
const WIDE = 1.2;

const rgb = (token: string) => {
  const value = Number.parseInt(token.slice(1), 16);
  return [(value >> 16) / 255, ((value >> 8) & 255) / 255, (value & 255) / 255] as const;
};

/**
 * One program for both: a point has its brightness in `a.w`; an arc's vertex has how far along it is, and `uArc` its age. A
 * uniform both shaders read has one precision in both, or the program doesn't link.
 */
const VERTEX = `
attribute vec4 a; uniform float uTurn, uTip, uPixel; uniform mediump float uArc; varying float vA; varying float vWarm;
void main() {
  float c = cos(uTurn), s = sin(uTurn);
  vec3 p = vec3(a.x * c + a.z * s, a.y, a.z * c - a.x * s);
  p = vec3(p.x, p.y * cos(uTip) - p.z * sin(uTip), p.y * sin(uTip) + p.z * cos(uTip));
  gl_Position = vec4(p.xy / ${WIDE.toFixed(1)}, 0.0, 1.0);
  float seen = smoothstep(0.02, 0.38, p.z);
  if (uArc < 0.0) {
    vWarm = a.w;
    vA = (0.22 + a.w * 0.95) * seen * (1.0 - 0.55 * smoothstep(0.45, 1.0, p.x));
    gl_PointSize = (1.2 + a.w * 2.6) * uPixel;
  } else {
    float head = uArc / ${FLIGHT.toFixed(1)};
    vA = (a.w <= head ? 1.0 : 0.0) * smoothstep(-0.05, 0.25, p.z)
      * (uArc > 90.0 ? 1.0 : (0.15 + 0.7 * a.w) * (1.0 - smoothstep(${FLIGHT.toFixed(1)}, ${(FLIGHT + FADE).toFixed(1)}, uArc)));
    vWarm = 0.0;
    gl_PointSize = 16.0 * uPixel;
  }
}`;
const FRAGMENT = `
precision mediump float;
uniform float uArc, uGlow; uniform vec3 uCool, uWarm, uVolt; varying float vA; varying float vWarm;
void main() {
  float r = length(gl_PointCoord - 0.5) * 2.0;
  float shape = uArc < 0.0 ? 1.0 - smoothstep(0.5, 1.0, r) : uGlow > 0.0 ? exp(-r * r * 9.0) * uGlow : 1.0;
  float a = vA * shape;
  gl_FragColor = vec4((uArc < 0.0 ? mix(uCool, uWarm, vWarm) : uVolt) * a, a);
}`;

/** Draws on `canvas`, or says it can't; returns what to do with each thing the page says from then on. */
function start({ canvas, cool, warm, volt }: Extract<ToPlanet, { canvas: OffscreenCanvas }>) {
  const gl = canvas.getContext("webgl", {
    alpha: true,
    antialias: false,
    failIfMajorPerformanceCaveat: true,
  });
  const program = gl?.createProgram();
  if (!gl || !program) {
    return null;
  }
  for (const [kind, source] of [
    [gl.VERTEX_SHADER, VERTEX],
    [gl.FRAGMENT_SHADER, FRAGMENT],
  ] as const) {
    const shader = gl.createShader(kind)!;
    gl.shaderSource(shader, source);
    gl.compileShader(shader);
    gl.attachShader(program, shader);
  }
  gl.linkProgram(program);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
    return null;
  }
  gl.useProgram(program);
  const at = (name: string) => gl.getUniformLocation(program, name);
  const [uTurn, uPixel, uArc, uGlow] = [at("uTurn"), at("uPixel"), at("uArc"), at("uGlow")];
  gl.uniform1f(at("uTip"), TIP);
  gl.uniform3f(at("uCool"), ...rgb(cool));
  gl.uniform3f(at("uWarm"), ...rgb(warm));
  gl.uniform3f(at("uVolt"), ...rgb(volt));
  gl.enable(gl.BLEND);
  gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);

  const world = lights();
  const points = world.length / 4;
  const buffer = gl.createBuffer();
  gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
  // The lights, then room for each arc.
  gl.bufferData(gl.ARRAY_BUFFER, world.byteLength + ARCS * STEPS * 16, gl.DYNAMIC_DRAW);
  gl.bufferSubData(gl.ARRAY_BUFFER, 0, world);
  const attribute = gl.getAttribLocation(program, "a");
  gl.enableVertexAttribArray(attribute);
  gl.vertexAttribPointer(attribute, 4, gl.FLOAT, false, 0, 0);

  const next = random(11);
  // Each arc's start, in the planet's own seconds: one after another from the first moment.
  const starts = Array.from({ length: ARCS }, (_, index) => index * 0.75 - 1.2);
  let turn = 0;

  /** A job from a city in view to a light in view, a fair way off. */
  function send(index: number): void {
    const inView = (one: ArrayLike<number> & Iterable<number>) => turned(one, turn)[2] > 0.35;
    const near = cities.filter(inView);
    const from = near[Math.floor(next() * near.length)] ?? cities[0]!;
    let to: number[] = from;
    for (let tries = 0; tries < 40; tries++) {
      const pick = Math.floor(next() * points) * 4;
      to = [...world.subarray(pick, pick + 3)];
      const close = from.reduce((sum, part, i) => sum + part * to[i]!, 0);
      if (inView(to) && close < 0.93 && close > 0.2) {
        break;
      }
    }
    const line = new Float32Array(STEPS * 4);
    arc(from, to, STEPS).forEach((point, step) => line.set([...point, step / (STEPS - 1)], step * 4));
    gl!.bufferSubData(gl!.ARRAY_BUFFER, world.byteLength + index * STEPS * 16, line);
  }
  starts.forEach((_, index) => send(index));

  function draw(clock: number): void {
    gl!.clear(gl!.COLOR_BUFFER_BIT);
    gl!.uniform1f(uTurn, turn);
    gl!.uniform1f(uArc, -1);
    gl!.drawArrays(gl!.POINTS, 0, points);
    for (let index = 0; index < ARCS; index++) {
      const age = clock - starts[index]!;
      if (age > FLIGHT + FADE) {
        starts[index] = clock + next() * 1.5;
        send(index);
      }
      if (age <= 0 || age > FLIGHT + FADE) {
        continue;
      }
      const first = points + index * STEPS;
      gl!.uniform1f(uArc, age);
      gl!.uniform1f(uGlow, 0);
      gl!.drawArrays(gl!.LINE_STRIP, first, STEPS);
      // The laptop it reaches, awake.
      const awake = Math.min(1, Math.max(0, age - FLIGHT) * 3) * Math.min(1, (FLIGHT + FADE - age) / 1.5);
      if (awake > 0) {
        gl!.uniform1f(uArc, 99);
        gl!.uniform1f(uGlow, awake);
        gl!.drawArrays(gl!.POINTS, first + STEPS - 1, 1);
      }
    }
  }

  let seen = false;
  let running = false;
  let lost = false;
  let clock = 0;
  let last = 0;
  let moved = performance.now();
  let slow = 0;
  let shown = false;

  function frame(now: number): void {
    const since = now - last;
    if (since >= FRAME_MS - 3) {
      last = now;
      // Eases down to rest over the last two seconds.
      const pace = Math.min(1, Math.max(0, (moved + REST_MS - now) / 2000));
      const step = Math.min(since, 100) / 1000;
      clock += step * pace;
      turn += SPIN * step * pace;
      draw(clock);
      slow = since > 90 ? slow + 1 : 0;
      if (pace === 0 || slow > 8) {
        running = false;
      }
    }
    if (running) {
      requestAnimationFrame(frame);
    }
  }
  const go = () => {
    const may = seen && !lost && slow <= 8 && performance.now() < moved + REST_MS;
    if (may && !running) {
      last = performance.now();
      requestAnimationFrame(frame);
    }
    running = may;
  };

  canvas.addEventListener("webglcontextlost", () => {
    lost = true;
    running = false;
    page.postMessage("gone");
  });
  return (message: Exclude<ToPlanet, { canvas: OffscreenCanvas }>) => {
    if ("side" in message) {
      canvas.width = message.side;
      canvas.height = message.side;
      gl.viewport(0, 0, message.side, message.side);
      gl.uniform1f(uPixel, message.point);
      draw(clock);
      if (!shown) {
        shown = true;
        page.postMessage("drawn");
      }
      return;
    }
    if ("seen" in message) {
      seen = message.seen;
    } else {
      moved = performance.now();
    }
    go();
  };
}

let told: ReturnType<typeof start> = null;
page.onmessage = ({ data }) => {
  if ("canvas" in data) {
    told = start(data);
    if (!told) {
      page.postMessage("gone");
    }
  } else {
    told?.(data);
  }
};
