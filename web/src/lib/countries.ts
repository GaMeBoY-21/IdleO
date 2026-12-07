import { region } from "./region";

/** A country's name in the reader's language: "Germany". */
export const countryName = (code: string): string =>
  new Intl.DisplayNames([region().language], { type: "region" }).of(code) ?? code;

/**
 * The country a browser looks like it's in, to offer first; the person says. India's time zone is India's alone, and otherwise
 * the language's region ("en-GB") is the best a browser has.
 */
export function likelyCountry(): string {
  const { timeZone, locale } = Intl.DateTimeFormat().resolvedOptions();
  if (timeZone === "Asia/Kolkata" || timeZone === "Asia/Calcutta") {
    return "IN";
  }
  return new Intl.Locale(navigator.language || locale).maximize().region ?? "IN";
}

/** The browser's own time zone, for a new account. */
export const browserTimeZone = (): string => Intl.DateTimeFormat().resolvedOptions().timeZone;
