import { gsap, magneticButtons, reduced, ScrollTrigger, smoothScroll } from "./feel";
import { themes } from "@/design/tokens";

/**
 * Direction C, "Idle → alive": type as the art. A giant, dim "idle" breathes as if asleep; under the cursor its letters
 * wake (heavier, lifted, lit in volt), with volt energy trailing the pointer. The first scroll puts "idle" to bed letter by
 * letter and raises "alive.", then a passage of type runs across the page.
 */
const volt = themes.dark.volt;

function letters(selector: string): HTMLElement[] {
  const word = document.querySelector<HTMLElement>(selector)!;
  const text = word.textContent;
  word.textContent = "";
  return Array.from(text, (char) => {
    const span = document.createElement("span");
    span.textContent = char;
    word.appendChild(span);
    return span;
  });
}
const idle = letters(".c-idle");
const alive = letters(".c-alive");

// Asleep: each letter breathes a little, out of step with the next.
const breaths = idle.map((letter, i) =>
  gsap.to(letter, {
    yPercent: 1.6,
    duration: 2.6 + i * 0.35,
    ease: "sine.inOut",
    yoyo: true,
    repeat: -1,
    delay: i * 0.4,
  }),
);

// Awake under the cursor.
let px = -9999;
let py = -9999;
addEventListener("pointermove", (event) => {
  px = event.clientX;
  py = event.clientY;
});
const weight = idle.map(() => 520);
const lift = idle.map(() => 0);
gsap.ticker.add(() => {
  idle.forEach((letter, i) => {
    const box = letter.getBoundingClientRect();
    const cx = box.left + box.width / 2;
    const cy = box.top + box.height / 2;
    const near = Math.exp(-((px - cx) ** 2 + (py - cy) ** 2) / (2 * (innerWidth * 0.16) ** 2));
    weight[i]! += (440 + near * 260 - weight[i]!) * 0.12;
    lift[i]! += (near * -6 - lift[i]!) * 0.1;
    letter.style.setProperty("--w", weight[i]!.toFixed(0));
    letter.style.setProperty("--lx", `${px - box.left}px`);
    letter.style.setProperty("--ly", `${py - box.top}px`);
    letter.style.translate = `0 ${lift[i]!.toFixed(2)}%`;
  });
});

// The energy: a volt trail that follows the pointer on a spring and fades.
const canvas = document.querySelector<HTMLCanvasElement>(".c-energy")!;
const paint = canvas.getContext("2d")!;
const ratio = Math.min(devicePixelRatio, 2);
function size(): void {
  canvas.width = innerWidth * ratio;
  canvas.height = innerHeight * ratio;
}
size();
addEventListener("resize", size);
const trail: { x: number; y: number }[] = [];
let hx = innerWidth / 2;
let hy = innerHeight / 2;
let vx = 0;
let vy = 0;
gsap.ticker.add(() => {
  if (px < -1000) {
    return;
  }
  vx = (vx + (px - hx) * 0.08) * 0.78;
  vy = (vy + (py - hy) * 0.08) * 0.78;
  hx += vx;
  hy += vy;
  trail.push({ x: hx, y: hy });
  if (trail.length > 26) {
    trail.shift();
  }
  paint.setTransform(ratio, 0, 0, ratio, 0, 0);
  paint.clearRect(0, 0, innerWidth, innerHeight);
  paint.globalCompositeOperation = "lighter";
  for (let i = 1; i < trail.length; i++) {
    const a = trail[i - 1]!;
    const b = trail[i]!;
    const t = i / trail.length;
    paint.strokeStyle = volt;
    paint.globalAlpha = t * 0.55;
    paint.lineWidth = 1 + t * 5;
    paint.lineCap = "round";
    paint.shadowColor = volt;
    paint.shadowBlur = 18;
    paint.beginPath();
    paint.moveTo(a.x, a.y);
    paint.lineTo(b.x, b.y);
    paint.stroke();
  }
  paint.globalAlpha = 1;
  const glow = paint.createRadialGradient(hx, hy, 0, hx, hy, 90);
  glow.addColorStop(0, `${volt}38`);
  glow.addColorStop(1, `${volt}00`);
  paint.fillStyle = glow;
  paint.fillRect(hx - 90, hy - 90, 180, 180);
});

smoothScroll();
magneticButtons();
gsap.set(alive, { yPercent: 70, opacity: 0, rotateX: -70, transformOrigin: "50% 100%" });
gsap.from(idle, { yPercent: 40, opacity: 0, duration: 1.6, ease: "expo.out", stagger: 0.08, delay: 0.1 });
gsap.from(".c-foot > *, .c-index", {
  y: 30,
  opacity: 0,
  duration: 1.2,
  ease: "expo.out",
  stagger: 0.1,
  delay: 0.5,
});
if (!reduced) {
  const tl = gsap.timeline({
    scrollTrigger: { trigger: "#dive", start: "top top", end: "bottom bottom", scrub: 1 },
  });
  tl.to(".c-foot, .c-index", { opacity: 0, y: -40, duration: 0.12 }, 0)
    .add(() => {
      for (const breath of breaths) {
        breath.pause();
      }
    }, 0.01)
    .to(
      idle,
      { yPercent: 60, rotateX: 80, opacity: 0, stagger: 0.04, duration: 0.18, ease: "power2.in" },
      0.04,
    )
    .to(
      alive,
      { yPercent: 0, rotateX: 0, opacity: 1, stagger: 0.04, duration: 0.22, ease: "power3.out" },
      0.16,
    )
    .to(
      ".c-alive",
      { scale: 0.34, x: "1vw", y: "-6vh", transformOrigin: "0% 0%", duration: 0.2, ease: "power2.inOut" },
      0.46,
    )
    .to(".c-passage", { opacity: 1, duration: 0.05 }, 0.55)
    .fromTo(
      ".c-passage",
      { x: "100vw" },
      {
        x: () => -(document.querySelector<HTMLElement>(".c-passage")!.scrollWidth - innerWidth * 0.6),
        duration: 0.45,
        ease: "none",
      },
      0.55,
    );
}
ScrollTrigger.refresh();
