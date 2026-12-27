/**
 * The GPUs page's measured speeds (ADR 0087): asks GET /v1/public/availability once the page has painted, and draws a row
 * for each model enough laptops here were measured with. None yet, an API older than this page, or one that can't be
 * reached: the page stays as built, with what's typical. Plain script: nothing of the app is loaded here.
 */
import { painted } from "../painted";
import { gpuName } from "@/lib/gpu";
import type { PublicAvailability } from "../pricing";

function draw(root: HTMLElement, measured: NonNullable<PublicAvailability["measured"]>): void {
  const body = root.querySelector("tbody")!;
  for (const { model, gpuMemoryGb, speed } of measured) {
    const row = body.insertRow();
    const name = document.createElement("th");
    name.scope = "row";
    name.textContent = gpuName(model);
    row.append(name);
    for (const text of [`${gpuMemoryGb} GB`, String(speed)]) {
      const cell = row.insertCell();
      cell.className = "tabular text-end";
      cell.textContent = text;
    }
  }
  root.hidden = false;
}

const root = document.querySelector<HTMLElement>("[data-measured]");
const api = root?.dataset.api;
if (root && api) {
  // After the first paint, so the page never waits on it.
  void painted.then(async () => {
    try {
      const response = await fetch(`${api}/v1/public/availability`, { signal: AbortSignal.timeout(10_000) });
      const { measured } = response.ok ? ((await response.json()) as PublicAvailability) : {};
      if (measured && measured.length > 0) {
        draw(root, measured);
      }
    } catch {
      // The page stays as built.
    }
  });
}
