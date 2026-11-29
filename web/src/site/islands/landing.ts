import { COMMISSION_PERCENT } from "@/lib/hosting";
import { formatPaise } from "@/lib/money";
import { earnings } from "../calculator";
import { shown, type PublicAvailability } from "../pricing";
import { timeOfDay, type Outcome } from "./availability";
import { livePrices } from "./prices";

/**
 * The home page's live parts (ADR 0029, web/DESIGN.md "Marketing expression"), from one ask of GET /v1/public/availability
 * after the page has painted: the prices, the strip of GPU sizes online now (shown only once the figures are real), and
 * the host's estimate, whose figure rolls to each new value (at once under reduced motion). Also the copy buttons. Plain
 * script, and none of it needs the motion build.
 */
const $ = (selector: string, parent: ParentNode = document) => parent.querySelector<HTMLElement>(selector);

const strip = $("[data-live-strip]");
const estimate = $("[data-estimate]");
const hours = $("#estimate-hours") as HTMLInputElement | null;
const month = $("[data-role=month]");
const detail = $("[data-role=detail]", estimate ?? document);
let data: PublicAvailability | null = null;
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
    month!.textContent = formatPaise(t === 1 ? to : Math.round(from + (to - from) * (1 - 2 ** (-10 * t))));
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
  const gb = Number(($("input:checked", estimate) as HTMLInputElement | null)?.value);
  const row = data?.classes.find((candidate) => candidate.gpuMemoryGb === gb);
  if (!row) {
    return;
  }
  const { range, kind } = shown(row);
  // The middle of the range, as the whole paise a minute a host can ask.
  const perMinute = Math.round((range.min + range.max) / 120);
  const result = earnings({
    priceRupeesPerHour: String((perMinute * 60) / 100),
    hoursFreePerDay: Number(hours.value),
    occupancyPercent: 100,
  });
  if (result) {
    roll(result.hostPerMonth);
    detail.textContent = `At ${formatPaise(result.pricePaisePerMin * 60)} an hour, the middle of today's ${kind} range for ${gb} GB, ${hours.value} h a day for 30 days, keeping ${100 - COMMISSION_PERCENT}%. Demand decides the hours; early on it may be low.`;
  }
}

function heard(outcome: Outcome): void {
  if (outcome.kind === "failed") {
    if (!data && detail) {
      detail.textContent = "We couldn't load today's prices, so there's no estimate yet.";
    }
    return;
  }
  data = outcome.data;
  update();
  if (strip) {
    for (const item of strip.querySelectorAll<HTMLElement>("[data-strip-class]")) {
      const online = data.classes.some(
        (row) => row.gpuMemoryGb === Number(item.dataset.stripClass) && row.online,
      );
      $("[data-role=dot]", item)?.classList.toggle("mk-dot-off", !online);
      $("[data-role=state]", item)!.textContent = online ? ": online" : ": none online";
    }
    $("[data-role=as-of]", strip)!.textContent =
      `${outcome.kind === "stale" ? "Last seen" : "As of"} ${timeOfDay(new Date(data.asOf))}`;
    strip.dataset.state = "loaded";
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
  const say = (words: string, name: string | null) => {
    button.textContent = words;
    button.setAttribute("aria-label", name ?? words);
  };
  navigator.clipboard.writeText(lines.length ? lines.join("\n") : source.textContent.trim()).then(
    () => {
      say("Copied", null);
      setTimeout(() => say("Copy", label), 1600);
    },
    () => say("Select and copy", null),
  );
});
