/**
 * Where the account is and how it reads (ADR 0066), as `GET /v1/me` says: what every amount, number, date and time on screen is
 * written by. Until it's known, the last visit's, or India's in the browser's own time zone.
 */
export type Region = { country: string; currency: string; language: string; timeZone?: string };

const INDIA: Region = { country: "IN", currency: "INR", language: "en" };

let current = INDIA;
const listeners = new Set<() => void>();

export const region = (): Region => current;

/** The region changed, or is known now: everything on screen is written again. */
export function setRegion(next: Region): void {
  if (JSON.stringify(next) !== JSON.stringify(current)) {
    current = next;
    listeners.forEach((listener) => listener());
  }
}

/** Calls back when the region changes; returns how to stop. No React here: the website uses this file too. */
export const onRegionChange = (listener: () => void): (() => void) => {
  listeners.add(listener);
  return () => listeners.delete(listener);
};

/** The reader's locale for dates and counts: "en-IN", "en-US", "de-DE". */
export const locale = (): string => `${current.language.split("-")[0]}-${current.country}`;

/** A browser's `Intl` formatter is slow to make: each is made once for a locale. */
function kept<T>(make: (locale: string, timeZone: string | undefined) => T): () => T {
  let of = "";
  let made: T;
  return () => {
    const now = `${locale()} ${current.timeZone ?? ""}`;
    if (now !== of) {
      made = make(locale(), current.timeZone);
      of = now;
    }
    return made;
  };
}

/** A date or time formatter in the account's language and time zone; `fixed` overrides the time zone. */
export function dateFormat(options: Intl.DateTimeFormatOptions): (value: string | number | Date) => string {
  const format = kept((in_, timeZone) => new Intl.DateTimeFormat(in_, { timeZone, ...options }));
  return (value) => format().format(new Date(value));
}

/** A moment's date and time on the clock where the account is, as numbers. */
export function dateFormatParts(): (
  value: number,
) => Record<"year" | "month" | "day" | "hour" | "minute", number> {
  const format = kept(
    (_, timeZone) =>
      new Intl.DateTimeFormat("en", {
        timeZone,
        hourCycle: "h23",
        year: "numeric",
        month: "numeric",
        day: "numeric",
        hour: "numeric",
        minute: "numeric",
      }),
  );
  return (value) =>
    Object.fromEntries(
      format()
        .formatToParts(value)
        .map((part) => [part.type, Number(part.value)]),
    ) as Record<"year" | "month" | "day" | "hour" | "minute", number>;
}

const numbers = kept((in_) => new Intl.NumberFormat(in_));

/** A count as the reader writes it: "1,00,000" in India, "100,000" in the US. */
export const formatCount = (count: number): string => numbers().format(count);
