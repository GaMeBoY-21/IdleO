import { region } from "./region";

/**
 * The one way the app shows money (web/DESIGN.md, principle 2; ADR 0066): a whole number of a currency's minor units, paise
 * or cents or yen, with every digit the currency has. In English rupees are grouped the Indian way, ₹1,23,456.78, and
 * everything else in thousands; another language writes money as it does. The control plane's `MoneyText` does the same, and
 * both read the cases in api/money-format.json. It never goes through floating point, and refuses anything that isn't a whole
 * number, rather than showing a wrong figure. The currency is the account's unless it's given.
 */
export function formatMoney(minor: number | bigint, currency = region().currency): string {
  const { format, digits } = formatter(currency);
  return format.format(decimal(whole(minor), digits) as unknown as number).replace("-", "−");
}

function whole(minor: number | bigint): bigint {
  if (typeof minor === "bigint") {
    return minor;
  }
  if (!Number.isSafeInteger(minor)) {
    throw new RangeError(`Money must be a whole number of minor units, not ${minor}`);
  }
  return BigInt(minor);
}

/** 12345 with 2 digits is "123.45": exact text, which `Intl` writes without rounding. */
function decimal(value: bigint, digits: number): string {
  const text = (value < 0n ? -value : value).toString().padStart(digits + 1, "0");
  const at = text.length - digits;
  return `${value < 0n ? "-" : ""}${text.slice(0, at)}${digits === 0 ? "" : `.${text.slice(at)}`}`;
}

type Formatter = { format: Intl.NumberFormat; digits: number };
const formatters = new Map<string, Formatter>();

function formatter(currency: string): Formatter {
  const language = region().language.split("-")[0] ?? "en";
  const locale = language === "en" ? (currency === "INR" ? "en-IN" : "en-US") : region().language;
  const key = `${locale} ${currency}`;
  const made = formatters.get(key) ?? {
    format: new Intl.NumberFormat(locale, { style: "currency", currency }),
    digits: fractionDigits(currency),
  };
  formatters.set(key, made);
  return made;
}

/** How many digits after the point a currency has: 2 for INR, 0 for JPY, 3 for BHD. */
export const fractionDigits = (currency = region().currency): number =>
  new Intl.NumberFormat("en", { style: "currency", currency }).resolvedOptions().maximumFractionDigits ?? 2;

/** A currency's sign alone, "₹" or "$", for a field's label. */
export const currencySign = (currency = region().currency): string =>
  formatter(currency)
    .format.formatToParts(0)
    .find((part) => part.type === "currency")?.value ?? currency;

/** The smallest amount a field takes, as its step: "0.01", or "1" for yen. */
export const moneyStep = (currency = region().currency): string => moneyInput(1, currency);

/**
 * Money typed by a person, "7.20" or "500", as minor units; null when it isn't a plain amount with at most the currency's
 * digits after the point. Parsed as text, never through floating point.
 */
export function parseMoney(text: string, currency = region().currency): number | null {
  const digits = fractionDigits(currency);
  const match = /^\s*(\d{1,9})(?:\.(\d+))?\s*$/.exec(text);
  if (!match || (match[2] ?? "").length > digits) {
    return null;
  }
  return Number(`${match[1]}${(match[2] ?? "").padEnd(digits, "0")}`);
}

/** Minor units as the plain text a field holds, "7.20": no sign and no grouping, for editing (formatMoney shows). */
export function moneyInput(minor: number, currency = region().currency): string {
  if (!Number.isSafeInteger(minor) || minor < 0) {
    throw new RangeError(`Money must be a whole, non-negative number of minor units, not ${minor}`);
  }
  return decimal(BigInt(minor), fractionDigits(currency));
}

/** Money without its minor digits when they're all zero: "₹500", "₹12.50", for a chip. */
export function formatShort(minor: number, currency = region().currency): string {
  const unit = 10 ** fractionDigits(currency);
  return minor % unit === 0 ? wholeUnits(minor / unit, currency) : formatMoney(minor, currency);
}

function wholeUnits(units: number, currency: string): string {
  return formatter(currency)
    .format.formatToParts(units)
    .filter(({ type }) => type !== "decimal" && type !== "fraction")
    .map(({ value }) => value)
    .join("");
}

/** A range of money, "₹7.20–10.80", the sign once when it comes first; one figure when both ends are the same. */
export function formatMoneyRange(min: number, max: number, currency = region().currency): string {
  return min === max
    ? formatMoney(min, currency)
    : `${formatMoney(min, currency)}–${withoutSign(formatMoney(max, currency), currency)}`;
}

/** The figure after a range's dash: its sign goes only when it leads, as it does in English. */
function withoutSign(text: string, currency: string): string {
  const sign = currencySign(currency);
  return text.startsWith(sign) ? text.slice(sign.length).trimStart() : text;
}

/**
 * An estimate, the one place money is rounded: "≈ ₹5–8", whole units, each end to the nearest (half up), in integer
 * arithmetic; "≈ ₹5" when both ends round alike; "under ₹1" when even the top is less than one. Only for what a session might
 * cost before it runs (web/DESIGN.md "Book"), never for a charge, a hold or credit. `per` divides both ends first: 60 for an
 * hour's price times minutes.
 */
export function formatEstimate(min: number, max: number, per = 1, currency = region().currency): string {
  if (!Number.isSafeInteger(min) || !Number.isSafeInteger(max) || min < 0 || max < min) {
    throw new RangeError(`An estimate needs whole amounts, low to high, not ${min} to ${max}`);
  }
  // A dollar is ninety rupees: an estimate in a currency like it keeps its cents, or every job would cost "under $1".
  const unit = currency === "INR" ? 100 * per : per;
  const round = (amount: number) => Math.floor((amount + unit / 2) / unit);
  const [low, high] = [round(min), round(max)];
  const text = (amount: number) =>
    currency === "INR" ? wholeUnits(amount, currency) : formatMoney(amount, currency);
  if (high === 0) {
    return `under ${text(1)}`;
  }
  return low === high
    ? `≈ ${text(high)}`
    : `≈ ${text(Math.max(low, 1))}–${withoutSign(text(high), currency)}`;
}
