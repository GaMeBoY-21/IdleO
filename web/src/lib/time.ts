/**
 * Times as renters read them (web/DESIGN.md "Times"): relative where it's about how long ago ("started 18 min ago"),
 * with the exact time, in the account's language and time zone (ADR 0066), a hover away; never seconds unless they matter.
 */
import { say } from "virtual:words";
import { dateFormat, region } from "./region";

const dateTime = /* @__PURE__ */ dateFormat({ dateStyle: "medium", timeStyle: "short" });
const inUtc = /* @__PURE__ */ dateFormat({
  day: "numeric",
  month: "short",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
  timeZone: "UTC",
});
const time = /* @__PURE__ */ dateFormat({ timeStyle: "short" });
const dayMonth = /* @__PURE__ */ dateFormat({ day: "numeric", month: "short" });
const date = /* @__PURE__ */ dateFormat({ dateStyle: "medium" });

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

export const formatDateTime = (iso: string) => dateTime(iso);

/** The exact moment, for a hover: in the reader's time zone, and for an admin in UTC too, as logs and other admins have it. */
export const exactly = (iso: string): string =>
  import.meta.env.IDLEO_WEB_SITE === "admin" ? `${dateTime(iso)} · ${inUtc(iso)} UTC` : dateTime(iso);

/** How far a time zone is ahead of UTC at a moment, in milliseconds. */
function ahead(at: number, timeZone: string | undefined): number {
  const parts = Object.fromEntries(
    new Intl.DateTimeFormat("en-GB", {
      timeZone,
      hourCycle: "h23",
      year: "numeric",
      month: "numeric",
      day: "numeric",
      hour: "numeric",
      minute: "numeric",
    })
      .formatToParts(at)
      .map(({ type, value }) => [type, Number(value)]),
  ) as Record<"year" | "month" | "day" | "hour" | "minute", number>;
  const there = Date.UTC(parts.year, parts.month - 1, parts.day, parts.hour, parts.minute);
  return there - Math.floor(at / 60_000) * 60_000;
}

/** When a date typed as YYYY-MM-DD starts in a time zone, the reader's unless it's given; null when it isn't a date. */
export function midnight(date: string, timeZone = region().timeZone): string | null {
  const utc = /^\d{4}-\d{2}-\d{2}$/.test(date.trim()) ? Date.parse(`${date.trim()}T00:00:00Z`) : NaN;
  if (Number.isNaN(utc)) {
    return null;
  }
  // Twice: the first guess may be on the other side of a clock change.
  const guess = utc - ahead(utc, timeZone);
  return new Date(utc - ahead(guess, timeZone)).toISOString();
}

/** When a date typed as YYYY-MM-DD is over: the next day's start, so "to the 30th" has the 30th in it. */
export function dayEnd(date: string, timeZone = region().timeZone): string | null {
  const start = midnight(date, "UTC");
  return start === null
    ? null
    : midnight(new Date(Date.parse(start) + 86_400_000).toISOString().slice(0, 10), timeZone);
}

/** One of UTC's hours as the reader's clock has it: 4 is "09:30" in India; `at` is minutes into their day. */
export function hourHere(utcHour: number): { label: string; at: number } {
  const today = Math.floor(Date.now() / 86_400_000) * 86_400_000;
  const at = (((utcHour * 60 + ahead(today, region().timeZone) / 60_000) % 1440) + 1440) % 1440;
  const two = (value: number) => String(value).padStart(2, "0");
  return { label: `${two(Math.floor(at / 60))}:${two(at % 60)}`, at };
}
export const formatTime = (value: string | number) => time(value);
/** A day without its year: 21 Oct. */
export const formatDayMonth = (value: string | number) => dayMonth(value);
/** A day, written out: 21 Oct 2026. */
export const formatDay = (value: string | number) => date(value);

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

/**
 * "just now", "18 min ago", "2 h ago", "yesterday", "3 days ago", then the date; "in 12 min" for a time to come.
 * Whole units, rounded down, so a time never reads as later than it is.
 */
export function formatRelative(iso: string, now: number): string {
  const diff = now - new Date(iso).getTime();
  const ahead = diff < 0;
  const span = Math.abs(diff);
  if (span < MINUTE) {
    return ahead ? say("in under a minute") : say("just now");
  }
  const words =
    span < HOUR ? `${Math.floor(span / MINUTE)} min` : span < DAY ? `${Math.floor(span / HOUR)} h` : null;
  if (words !== null) {
    return ahead ? `in ${words}` : `${words} ago`;
  }
  if (!ahead && span < 2 * DAY) {
    return say("yesterday");
  }
  if (!ahead && span < 7 * DAY) {
    return `${Math.floor(span / DAY)} days ago`;
  }
  return dayMonth(iso);
}

/** "2 min 30 s", "41 min", "1 h 05 min": how long between two moments; seconds only while they matter. */
export function formatDuration(fromIso: string, to: number | string): string {
  const seconds = Math.max(0, Math.round((new Date(to).getTime() - new Date(fromIso).getTime()) / 1000));
  if (seconds < 60) {
    return `${seconds} s`;
  }
  const minutes = Math.floor(seconds / 60);
  if (minutes < 10) {
    return `${minutes} min ${String(seconds % 60).padStart(2, "0")} s`;
  }
  if (minutes < 60) {
    return `${minutes} min`;
  }
  return `${Math.floor(minutes / 60)} h ${String(minutes % 60).padStart(2, "0")} min`;
}

/** A running clock, "18:04" or "1:02:05": whole seconds since `fromIso`, never negative. */
export function formatElapsed(fromIso: string, to: number | string): string {
  const total = Math.max(0, Math.floor((new Date(to).getTime() - new Date(fromIso).getTime()) / 1000));
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = String(total % 60).padStart(2, "0");
  return hours > 0 ? `${hours}:${String(minutes).padStart(2, "0")}:${seconds}` : `${minutes}:${seconds}`;
}
