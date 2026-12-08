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
    document.documentElement.lang = spoken === "en" ? `en-${region.country}` : spoken;
    document.documentElement.dir = /^(ar|fa|he|ur)\b/.test(spoken) ? "rtl" : "ltr";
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
