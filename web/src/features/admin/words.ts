import { say } from "virtual:words";
import { formatMoney } from "@/lib/money";
import { readable } from "@/lib/states";
import { WORDS } from "./word-list";

export { WORDS };

/** A code in words; a sentence with codes in it, its codes in words. */
export function word(code: string): string {
  const known = WORDS[code];
  if (known !== undefined) {
    return known;
  }
  // A code and what it was about: `driver_too_old:531.79`.
  const about = /^([a-z0-9]+(?:_[a-z0-9]+)*):(\S+)$/.exec(code);
  if (about) {
    return `${say(word(about[1]!))}: ${say(word(about[2]!))}`;
  }
  if (/^[A-Z0-9]+(_[A-Z0-9]+)*$/.test(code) || /^[a-z0-9]+(_[a-z0-9]+)+$/.test(code)) {
    const spaced = code.replaceAll("_", " ").toLowerCase();
    return spaced.charAt(0).toUpperCase() + spaced.slice(1);
  }
  return code.replace(
    /\b([a-z0-9]+(?:_[a-z0-9]+)+)\b(:(?=\S))?/g,
    (_, found: string, about?: string) =>
      `${(WORDS[found] ?? found.replaceAll("_", " ")).replace(/^[A-Z](?=[a-z])/, (first) => first.toLowerCase())}${about ? ": " : ""}`,
  );
}

// Records in words (web/DESIGN.md "Formats"): an action's code, a change's fields and values, ids inside a sentence.
// The codes stay where an admin types them (the Audit's Action filter) and in each one's tooltip.

const UUID = /\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/gi;

/** Whole ids in a sentence, each cut to its last eight characters ("user …00000001"), as the console's ids show. */
export const shortIds = (text: string) => text.replace(UUID, (id) => `…${id.slice(-8)}`);

/** An action's code in words: `host.activate` reads "Host: activate", `credit.grant` "Credit: grant". */
export function actionWords(code: string): string {
  const [what = "", ...verb] = code.split(".");
  const object = readable(what.replaceAll("-", " "));
  return verb.length === 0 ? object : `${object}: ${verb.join(" ").replaceAll(/[-_]/g, " ")}`;
}

/** A field's name in words: `amountPaise` reads "Amount", `suspension_cause` "Suspension cause". */
const fieldWords = (field: string) =>
  readable(
    field
      .replace(/Paise$/, "")
      .replaceAll(/([a-z])([A-Z])/g, "$1 $2")
      .replaceAll(/[-_]/g, " "),
  );

function valueWords(field: string, value: unknown, currency = "INR"): string {
  if (value === null || value === undefined || value === "") {
    return "none";
  }
  if (typeof value === "number" && field.endsWith("Paise")) {
    return formatMoney(value, currency);
  }
  if (typeof value === "boolean") {
    return value ? "yes" : "no";
  }
  if (typeof value === "string") {
    return shortIds(value.replaceAll("_", " ").toLowerCase());
  }
  if (typeof value === "number") {
    return value.toLocaleString("en-IN");
  }
  return Array.isArray(value) ? `${value.length} items` : "changed";
}

/** A record's fields, as the Audit keeps them before and after an action: "Status: pending; Paused: no". */
export function changeWords(value: Record<string, unknown> | null | undefined): string {
  if (!value) {
    return "—";
  }
  const currency = typeof value.currency === "string" ? value.currency : undefined;
  const parts = Object.entries(value).map(
    ([field, each]) => `${fieldWords(field)}: ${valueWords(field, each, currency)}`,
  );
  return parts.length === 0 ? "—" : parts.join("; ");
}

// An approval asked for before its changes said their currency: the rupee was the only one.
const RUPEES_CHANGE = /^(free credit|refund)\b/;

/** One value of an approval's change: money in its currency where the change is money, words otherwise. */
export function approvalValue(change: { what: string; currency?: string | null }, value: unknown): string {
  const currency = change.currency ?? (RUPEES_CHANGE.test(change.what) ? "INR" : null);
  return typeof value === "number" && currency !== null
    ? formatMoney(value, currency)
    : valueWords("", value);
}
