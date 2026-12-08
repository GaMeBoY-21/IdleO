import { formatMoney } from "@/lib/money";
import { earnings, middlePrice } from "./calculator";
import type { HourlyRange } from "./pricing";

/**
 * The home page's estimate (web/DESIGN.md "Marketing expression"): what a host would keep in 30 days for a GPU size's
 * range and the hours a day it's rented, at the middle of the range. The page draws the first one at build time and its
 * script (src/site/islands/landing.ts) every one after, with the same reckoning.
 */
export function estimateFor(range: HourlyRange, hours: number) {
  return earnings({
    pricePerHour: middlePrice(range),
    hoursFreePerDay: hours,
    occupancyPercent: 100,
  });
}

/** The words under the estimate: how it was reckoned. */
export function estimateDetail(
  pricePerHour: number,
  kind: string,
  hours: number | string,
  share: number | string | undefined,
) {
  return `At a ${kind} ${formatMoney(pricePerHour)} an hour, ${hours} h a day, keeping ${share}%. Early on, demand may be low.`;
}
