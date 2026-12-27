import { say } from "virtual:words";
import { brand } from "@/brand/brand";
import { formatMoney } from "@/lib/money";
import {
  exampleCost,
  formatRange,
  sessionsSoFar,
  shown,
  type ClassRow,
  type PublicAvailability,
} from "../pricing";
import { timeOfDay, watchAvailability, type Outcome } from "./availability";

/**
 * The live prices (ADR 0029) wherever a page has them: pricing, Rent and the home page, in place of the price table's
 * typical ones the page was built with. `onOutcome` hears each answer too, for the home page's other live parts.
 */

/** A part of a row or of the page, if this page has it: the home page's table draws fewer parts than the pricing page. */
function part(parent: Element, role: string): HTMLElement | null {
  return parent.querySelector<HTMLElement>(`[data-role="${role}"]`);
}

function show(element: HTMLElement | null, text: string | null): void {
  if (!element) {
    return;
  }
  element.hidden = text === null;
  if (text !== null) {
    element.textContent = say(text);
  }
}

/** A row's figure, and beside it which it is, once some row differs from the rest (`some` are online). */
function fillRow(row: HTMLElement, data: ClassRow, some: boolean): void {
  const { range, kind } = shown(data);
  show(part(row, "price"), formatRange(range));
  show(
    part(row, "kind"),
    some ? (kind === "live" ? "Live" : data.online ? "Online now" : "None online") : null,
  );
  row.dataset.state = kind;
}

/**
 * Live figures in place of the typical ones; if the API can't be reached, the typical ones stay, labelled so, and if a
 * refresh fails, the last figures stay and the status line says from when.
 */
function render(root: HTMLElement, outcome: Outcome): void {
  if (outcome.kind === "failed") {
    return;
  }
  root.dataset.state = outcome.kind;
  const data: PublicAvailability = outcome.data;
  const online = data.classes.some((row) => row.online);
  for (const row of root.querySelectorAll<HTMLElement>("[data-class-row]")) {
    const found = data.classes.find((candidate) => candidate.gpuMemoryGb === Number(row.dataset.classRow));
    if (found) {
      fillRow(row, found, online);
    }
  }
  for (const example of document.querySelectorAll<HTMLElement>("[data-example]")) {
    show(
      part(example, "cost"),
      exampleCost(
        {
          label: example.dataset.label ?? "",
          minutes: Number(example.dataset.minutes),
          gpuMemoryGb: Number(example.dataset.gb),
        },
        data.classes,
      ),
    );
  }
  const live = data.classes.some((row) => row.livePricePaisePerHour);
  const asOf = timeOfDay(new Date(data.asOf));
  show(
    part(root, "status"),
    outcome.kind === "stale"
      ? `Couldn't refresh. Prices from ${asOf}; trying again in a minute.`
      : live
        ? `Live prices where enough hosts are online, typical elsewhere, as of ${asOf}.`
        : online
          ? `Typical prices: too few hosts online for live ones, as of ${asOf}.`
          : `Typical prices: no GPUs are online right now, as of ${asOf}.`,
  );
  // One line whose height the page already holds: what a new account starts with, and how many sessions have run.
  const credit = part(root, "credit");
  if (credit) {
    credit.textContent = [
      data.startingCreditPaise === null
        ? null
        : `New accounts start with ${formatMoney(data.startingCreditPaise)} of credit.`,
      sessionsSoFar(data.sessionsRun, brand.name),
    ]
      .flatMap((line) => (line ? [say(line)] : []))
      .join(" ");
  }
}

export function livePrices(root: HTMLElement, onOutcome?: (outcome: Outcome) => void): void {
  const api = root.dataset.api;
  if (!api) {
    return;
  }
  watchAvailability(api, (outcome) => {
    render(root, outcome);
    onOutcome?.(outcome);
  });
}
