import { startPlanet } from "./planet";

/**
 * The home page's planet (ADR 0086, web/DESIGN.md "The website"), a build of its own (vite.motion.config.ts) that
 * src/site/islands/motion.ts loads once the page has painted. A capable GPU gets the live one; reduced motion, Save-Data, two
 * cores or two gigabytes, or no GPU get its still frame. The page is whole without either.
 */
const host = document.querySelector<HTMLElement>("[data-planet]");
if (host) {
  const nav = navigator as Navigator & { deviceMemory?: number; connection?: { saveData?: boolean } };
  const still =
    matchMedia("(prefers-reduced-motion: reduce)").matches ||
    nav.connection?.saveData ||
    (nav.hardwareConcurrency || 4) <= 2 ||
    (nav.deviceMemory ?? 8) <= 2;
  // Fetched only where it's drawn: a live planet needs none of it.
  const drawStill = () => void import("./still").then((module) => module.drawStill(host));
  if (still || !startPlanet(host, drawStill)) {
    drawStill();
  }
}
