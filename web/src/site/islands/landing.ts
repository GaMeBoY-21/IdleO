import { say } from "virtual:words";
import { formatMoney } from "@/lib/money";
import { onRegionChange } from "@/lib/region";
import { estimateDetail, estimateFor } from "../estimate";
import { shown, typicalRows, type ClassRow, type HourlyRange } from "../pricing";
import type { Outcome } from "./availability";
import { livePrices } from "./prices";

/**
 * The home page's live parts (ADR 0029, web/DESIGN.md "Marketing expression"): the prices, drawn typical and made live
 * once GET /v1/public/availability answers (src/site/islands/prices.ts), and the host's estimate, drawn at build time from
 * the same typical prices and worked again for each choice, its figure rolling to each new value (at once under reduced
 * motion), the day's rented hours lit. Also the copy buttons. Plain script, and none of it needs the motion build.
 */
const $ = (selector: string, parent: ParentNode = document) => parent.querySelector<HTMLElement>(selector);

const estimate = $("[data-estimate]");
const hours = $("#estimate-hours") as HTMLInputElement | null;
const month = $("[data-role=month]");
const detail = $("[data-role=detail]", estimate ?? document);
let rows: ClassRow[] = typicalRows(
  JSON.parse(estimate?.dataset.typical ?? "{}") as Record<number, HourlyRange>,
);
let shownPaise = Number.NaN;
let frame = 0;

/** Rolls the estimate's figure from what it showed to `to` paise, quickly then settling. */
function roll(to: number): void {
  const from = shownPaise;
  shownPaise = to;
  cancelAnimationFrame(frame);
  const start = performance.now();
  const instant = Number.isNaN(from) || matchMedia("(prefers-reduced-motion: reduce)").matches;
  const step = (now: number) => {
    const t = instant ? 1 : Math.min(1, (now - start) / 700);
    month!.textContent = formatMoney(t === 1 ? to : Math.round(from + (to - from) * (1 - 2 ** (-10 * t))));
    if (t < 1) {
      frame = requestAnimationFrame(step);
    }
  };
  step(start);
}

function update(): void {
  if (!estimate || !hours || !detail) {
    return;
  }
  $("[data-role=hours]", estimate)!.textContent = hours.value;
  const day = $("[data-role=day]", estimate);
  day
    ?.querySelectorAll("span")
    .forEach((hour, index) => hour.toggleAttribute("data-on", index >= 24 - Number(hours.value)));
  const gb = Number(($("input:checked", estimate) as HTMLInputElement | null)?.value);
  const row = rows.find((candidate) => candidate.gpuMemoryGb === gb);
  if (!row) {
    return;
  }
  const { range, kind } = shown(row);
  const result = estimateFor(range, Number(hours.value));
  if (result) {
    roll(result.hostPerMonth);
    const { share } = estimate.dataset;
    const reckoned = estimateDetail(result.pricePerHour, kind, hours.value, share);
    detail.textContent = say(reckoned);
  }
}

// In another currency the figure is another figure: nothing to roll from.
onRegionChange(() => {
  shownPaise = Number.NaN;
});

function heard(outcome: Outcome): void {
  if (outcome.kind !== "failed") {
    rows = outcome.data.classes;
    update();
  }
}

estimate?.addEventListener("input", update);
const prices = $("[data-live-prices]");
if (prices) {
  livePrices(prices, heard);
}

// Copy buttons: the text of the element they name, a code block's lines joined as lines.
document.addEventListener("click", (event) => {
  const button = (event.target as Element).closest<HTMLButtonElement>("button[data-copy]");
  const source = button && document.getElementById(button.dataset.copy!);
  if (!button || !source) {
    return;
  }
  const lines = [...source.querySelectorAll(".mk-code-line")].map((line) => line.textContent);
  const label = button.getAttribute("aria-label");
  const tell = (words: string, name: string | null) => {
    button.textContent = say(words);
    button.setAttribute("aria-label", name ?? say(words));
  };
  navigator.clipboard.writeText(lines.length ? lines.join("\n") : source.textContent.trim()).then(
    () => {
      tell("Copied", null);
      setTimeout(() => tell("Copy", label), 1600);
    },
    () => tell("Select and copy", null),
  );
});
