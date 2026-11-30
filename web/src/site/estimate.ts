import { formatPaise } from "@/lib/money";
import { earnings } from "./calculator";
import type { HourlyRange } from "./pricing";

/**
 * The home page's estimate (web/DESIGN.md "Marketing expression"): what a host would keep in 30 days for a GPU size's
 * range and the hours a day it's rented, at the middle of the range. The page draws the first one at build time and its
 * script (src/site/islands/landing.ts) every one after, with the same reckoning.
 */
export function estimateFor(range: HourlyRange, hours: number) {
  // The middle of the range, as the whole paise a minute a host can ask.
  const perMinute = Math.round((range.min + range.max) / 120);
  return earnings({
    priceRupeesPerHour: String((perMinute * 60) / 100),
    hoursFreePerDay: hours,
    occupancyPercent: 100,
  });
}

/** The words under the estimate: how it was reckoned. */
export function estimateDetail(
  pricePaisePerMin: number,
  kind: string,
  gb: number,
  hours: number | string,
  share: number,
) {
  return `At ${formatPaise(pricePaisePerMin * 60)} an hour, the middle of the ${kind} range for ${gb} GB, ${hours} h a day for 30 days, keeping ${share}%. Demand decides the hours; early on it may be low.`;
}
