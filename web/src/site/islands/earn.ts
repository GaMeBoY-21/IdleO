import { say } from "virtual:words";
import { formatMoney } from "@/lib/money";
import { onRegionChange } from "@/lib/region";
import { earnings, earningsDetail, middlePrice, priceHint } from "../calculator";
import { shown, typicalRows, type ClassRow, type HourlyRange } from "../pricing";
import { watchAvailability, type Outcome } from "./availability";
import { showCountries } from "./countries";
import { showRelease } from "./release";

/**
 * The earnings calculator's page (ADR 0029): works the arithmetic of src/site/calculator.ts on what the person
 * chooses. The page is built with the price table's typical range for 12 GB already in the price and worked; a change of
 * GPU memory, and later the live range, fill the price again unless the person has typed their own. Nothing is counted
 * on the server and nothing is kept.
 */
const root = document.querySelector<HTMLElement>("[data-calculator]");

if (root) {
  const gpu = document.getElementById("calc-class") as HTMLSelectElement;
  const price = document.getElementById("calc-price") as HTMLInputElement;
  const hours = document.getElementById("calc-hours") as HTMLInputElement;
  const occupancy = document.getElementById("calc-occupancy") as HTMLSelectElement;
  const hint = root.querySelector<HTMLElement>('[data-role="hint"]')!;
  const perDay = root.querySelector<HTMLElement>('[data-role="per-day"]')!;
  const perMonth = root.querySelector<HTMLElement>('[data-role="per-month"]')!;
  const detail = root.querySelector<HTMLElement>('[data-role="detail"]')!;
  let rows: ClassRow[] = typicalRows(JSON.parse(root.dataset.typical ?? "{}") as Record<number, HourlyRange>);
  let typed = false;
  // What they typed was in the other currency.
  onRegionChange(() => {
    typed = false;
  });

  const suggestion = () => {
    const row = rows.find((candidate) => candidate.gpuMemoryGb === Number(gpu.value));
    return row ? shown(row) : null;
  };

  const update = () => {
    const result = earnings({
      pricePerHour: price.value,
      hoursFreePerDay: Number(hours.value),
      occupancyPercent: Number(occupancy.value),
    });
    if (!result) {
      perDay.textContent = "–";
      perMonth.textContent = "–";
      detail.textContent = say("Enter a price, 1 to 24 hours, and a share to see an estimate.");
      return;
    }
    perDay.textContent = formatMoney(result.hostPerDay);
    perMonth.textContent = formatMoney(result.hostPerMonth);
    detail.textContent = say(earningsDetail(result));
  };

  const suggest = () => {
    const found = suggestion();
    if (!found) {
      return;
    }
    hint.textContent = say(priceHint(found.range, found.kind));
    if (!typed) {
      price.value = middlePrice(found.range);
      update();
    }
  };

  price.addEventListener("input", () => {
    typed = true;
    update();
  });
  gpu.addEventListener("change", suggest);
  hours.addEventListener("input", update);
  occupancy.addEventListener("change", update);

  const api = root.dataset.api;
  if (api) {
    watchAvailability(api, (outcome: Outcome) => {
      if (outcome.kind !== "failed") {
        rows = outcome.data.classes;
        suggest();
      }
    });
  }
}

const download = document.querySelector<HTMLElement>("[data-download]");
if (download) {
  showRelease(download);
}
showCountries();
