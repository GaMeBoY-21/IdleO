/**
 * The currencies a visitor can see the website's prices in (ADR 0066): those the European Central Bank publishes a rate for that
 * people pay in, rupees first. Only the pages as built read this list: in the browser it's the choice's own options.
 */
export const CURRENCIES = [
  "INR USD EUR GBP AUD BRL CAD CHF CZK DKK HKD HUF IDR ILS ISK JPY KRW MXN MYR NOK NZD PHP PLN RON SEK SGD THB TRY ZAR",
].flatMap((codes) => codes.split(" "));

/** Under comprehensive sanctions, so they never open (ADR 0066): nobody there is told they'll hear from us. */
const NEVER = "CU IR KP SY";

/** Every other country by its English name, for the form that asks to be told when one opens. */
export function countries(): { code: string; name: string }[] {
  const names = new Intl.DisplayNames(["en"], { type: "region", fallback: "none" });
  const found: { code: string; name: string }[] = [];
  const letters = Array.from({ length: 26 }, (_, index) => String.fromCharCode(65 + index));
  for (const first of letters) {
    for (const second of letters) {
      const code = first + second;
      const name = names.of(code);
      // Names `Intl` has beside the countries': groups of them, test codes and countries that are gone.
      if (name && !NEVER.includes(code) && !NOT_COUNTRIES.includes(code)) {
        found.push({ code, name });
      }
    }
  }
  return found.sort((a, b) => a.name.localeCompare(b.name));
}

const NOT_COUNTRIES =
  "AC AN BU CP CQ CS CT DD DG DY EA EU EZ FQ FX HV IC JT MI NH NQ NT PC PU PZ QO QU RH SU TA TP UK UN VD WK XA XB XK YD YU ZR ZZ";
