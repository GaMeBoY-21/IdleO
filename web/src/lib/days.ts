/**
 * Days as a list groups by them, in the reader's own time zone (ADR 0066). Apart from lib/time, and kept out of the
 * first screen's script (vite.config.ts, LATER): only later screens group by the day.
 */
import { dateFormat, region } from "./region";

const dayMonth = /* @__PURE__ */ dateFormat({ day: "numeric", month: "short" });

/** The calendar day a moment falls on, in the reader's own time zone ("2026-10-07"): what a day's group is keyed by. */
export const dayOf = (value: string | number) =>
  new Intl.DateTimeFormat("en-CA", {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    timeZone: region().timeZone,
  }).format(new Date(value));

/** A day's heading: "Today", "Yesterday", then the date ("12 Oct"). */
export function dayHeading(value: string, now: number): string {
  const day = dayOf(value);
  if (day === dayOf(now)) {
    return "Today";
  }
  if (day === dayOf(now - 24 * 60 * 60_000)) {
    return "Yesterday";
  }
  return dayMonth(value);
}
