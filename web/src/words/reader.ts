import { languages, speak } from "virtual:words";
import { setRegion, type Region } from "@/lib/region";

/** The language whose words the page has. */
let spoken = "en";

/**
 * The account's region (ADR 0066), with its language's words fetched first, so a page is never drawn in half of each. With no file
 * for it, or if it can't be fetched, everything stays in English. `lang` says which it is, for a screen reader, and `dir` which
 * way it runs.
 */
export function readIn(region: Region): void {
  const name = [region.language, region.language.split("-")[0]!].find((tag) => tag in languages) ?? "en";
  const draw = () => {
    // Written only when they change: this runs for every word from the account's query, and writing either, even as it
    // was, has the browser restyle the whole page (a long table then drops frames as it scrolls).
    const root = document.documentElement;
    const lang = spoken === "en" ? `en-${region.country}` : spoken;
    const dir = /^(ar|fa|he|ur)\b/.test(spoken) ? "rtl" : "ltr";
    if (root.lang !== lang) {
      root.lang = lang;
    }
    if (root.dir !== dir) {
      root.dir = dir;
    }
    setRegion(region);
  };
  if (name === spoken) {
    draw();
    return;
  }
  const load = languages[name];
  (load ? load().then((file) => file.default) : Promise.resolve({})).then(
    (table) => {
      speak(table);
      spoken = name;
      draw();
    },
    () => draw(),
  );
}
